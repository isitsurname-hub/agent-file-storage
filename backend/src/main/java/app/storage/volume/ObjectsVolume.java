package app.storage.volume;

import app.storage.access.Failure;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

public final class ObjectsVolume {
    private static final Path ROOT = Path.of("/private");
    private static final Path OBJECTS = ROOT.resolve("objects");
    private static final Path QUARANTINE = ROOT.resolve("quarantine");
    private static final FileAttribute<?> PRIVATE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    private final PairLease lease;

    public ObjectsVolume(PairLease lease) { this.lease = lease; }

    public record Blob(long size, byte[] digest) {}

    private static Path file(UUID key) { return Path.of(key + ".bin"); }
    private static String shard(UUID key) { return key.toString().substring(0, 2); }

    private static void check(Path path, boolean directory, int uid, int mode) throws IOException {
        var a = Files.readAttributes(path, "unix:uid,gid,mode,nlink", NOFOLLOW_LINKS);
        if (!a.get("uid").equals(uid) || !a.get("gid").equals(10001)
                || !a.get("mode").equals(mode | (directory ? 040000 : 0100000))
                || (!directory && !a.get("nlink").equals(1))) throw new IOException("Unsafe object metadata");
    }

    private SecureDirectoryStream<Path> open(String shard) throws IOException {
        // ROOT and objects are root-owned and never writable by the runtime user.
        try (var root = (SecureDirectoryStream<Path>) Files.newDirectoryStream(ROOT)) {
            if (shard == null) {
                check(QUARANTINE, true, 10001, 0700);
                return root.newDirectoryStream(Path.of("quarantine"), NOFOLLOW_LINKS);
            }
            check(OBJECTS, true, 0, 0750);
            try (var objects = root.newDirectoryStream(Path.of("objects"), NOFOLLOW_LINKS)) {
                check(OBJECTS.resolve(shard), true, 10001, 0700);
                return objects.newDirectoryStream(Path.of(shard), NOFOLLOW_LINKS);
            }
        }
    }

    private static Object identity(SecureDirectoryStream<Path> dir, Path path) throws IOException {
        var a = dir.getFileAttributeView(path, BasicFileAttributeView.class, NOFOLLOW_LINKS).readAttributes();
        if (!a.isRegularFile() || a.fileKey() == null) throw new IOException("Invalid object");
        return a.fileKey();
    }

    private static FileChannel channel(SecureDirectoryStream<Path> dir, Path name, boolean create) throws IOException {
        var c = create ? dir.newByteChannel(name, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS), PRIVATE)
                : dir.newByteChannel(name, Set.of(READ, NOFOLLOW_LINKS));
        if (c instanceof FileChannel f) return f;
        c.close();
        throw new IOException("Unsupported provider");
    }

    public static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public long free() throws IOException { return Files.getFileStore(ROOT).getUsableSpace(); }

    public Blob stage(UUID key, InputStream input, long size, long deadline) {
        try (var dir = open(shard(key))) {
            var name = file(key);
            var hash = digest();
            Object created;
            try (var out = channel(dir, name, true)) {
                created = identity(dir, name);
                byte[] buffer = new byte[65536];
                long left = size;
                while (true) {
                    int n;
                    try {
                        n = input.read(buffer, 0, (int) Math.min(buffer.length, left + 1));
                    } catch (IOException broken) {
                        throw Failure.invalid();
                    }
                    if (System.nanoTime() - deadline >= 0) throw new Failure(503, "TIMEOUT");
                    if (n < 0 && left == 0) break;
                    if (n <= 0 || n > left) throw Failure.invalid();
                    hash.update(buffer, 0, n);
                    var bytes = ByteBuffer.wrap(buffer, 0, n);
                    while (bytes.hasRemaining()) out.write(bytes);
                    left -= n;
                }
                out.force(true);
                if (out.size() != size) throw new IOException();
            } catch (Failure aborted) {
                dir.deleteFile(name);
                throw aborted;
            }
            check(OBJECTS.resolve(shard(key)).resolve(name), false, 10001, 0600);
            if (!created.equals(identity(dir, name))) throw new IOException();
            return new Blob(size, hash.digest());
        } catch (IOException e) {
            lease.block();
            throw Failure.unavailable();
        }
    }

    public FileChannel reader(UUID key, long size) throws IOException {
        try (var dir = open(shard(key))) {
            Path name = file(key);
            Object before = identity(dir, name);
            check(OBJECTS.resolve(shard(key)).resolve(name), false, 10001, 0600);
            var in = channel(dir, name, false);
            try {
                if (in.size() != size || !before.equals(identity(dir, name))) throw new IOException();
                return in;
            } catch (Exception e) {
                in.close();
                throw e;
            }
        }
    }

    public void unlink(UUID key) throws IOException {
        try (var dir = open(shard(key))) {
            try {
                identity(dir, file(key));
                check(OBJECTS.resolve(shard(key)).resolve(file(key)), false, 10001, 0600);
                dir.deleteFile(file(key));
            } catch (NoSuchFileException absent) {
                // A crash between unlink and Q15 is recoverable.
            }
        }
    }

    private static byte[] hash(FileChannel in) throws IOException {
        var buffer = ByteBuffer.allocate(65536);
        var digest = digest();
        while (in.read(buffer) >= 0) {
            digest.update(buffer.flip());
            buffer.clear();
        }
        return digest.digest();
    }

    public void reconcile(Map<UUID,Blob> live, Set<UUID> retired) throws IOException {
        try (var root = Files.newDirectoryStream(ROOT)) {
            for (var entry : root)
                if (!Set.of("objects","quarantine","owner.lock","marker","restoring")
                        .contains(entry.getFileName().toString())) throw new IOException("Unexpected entry");
        }
        check(OBJECTS, true, 0, 0750);
        try (var dirs = Files.newDirectoryStream(OBJECTS)) {
            for (var d : dirs)
                if (!d.getFileName().toString().matches("[0-9a-f]{2}")) throw new IOException();
        }
        try (var q = open(null)) {
            for (var p : q) check(p, false, 10001, 0600);
        }
        List<Path> unknown = new ArrayList<>();
        Set<UUID> missing = new HashSet<>(live.keySet());
        for (int i = 0; i < 256; i++) {
            var bucket = "%02x".formatted(i);
            try (var dir = open(bucket)) {
                for (var path : dir) {
                    check(path, false, 10001, 0600);
                    var name = path.getFileName().toString();
                    UUID key = null;
                    if (name.length() == 40 && name.endsWith(".bin")) {
                        try { key = UUID.fromString(name.substring(0, 36)); }
                        catch (IllegalArgumentException ignored) {}
                    }
                    if (key == null || !file(key).equals(path.getFileName()) || !shard(key).equals(bucket)) {
                        unknown.add(path);
                    } else if (missing.remove(key)) {
                        var blob = live.get(key);
                        try (var in = reader(key, blob.size)) {
                            if (!MessageDigest.isEqual(hash(in), blob.digest)) throw new IOException("Corrupt object");
                        }
                    } else if (!retired.contains(key)) unknown.add(path);
                }
            }
        }
        if (!missing.isEmpty()) throw new IOException("Missing objects");
        // Exercise the runtime provider before cleanup or readiness.
        var probe = UUID.randomUUID();
        stage(probe, InputStream.nullInputStream(), 0, System.nanoTime() + 30_000_000_000L);
        unlink(probe);
        for (var path : unknown) quarantine(path);
    }

    private void quarantine(Path path) throws IOException {
        var source = path.getFileName();
        try (var dir = open(path.getParent().getFileName().toString()); var q = open(null)) {
            Object original = identity(dir, source);
            check(path, false, 10001, 0600);
            Path target = source;
            while (true) {
                FileChannel fresh;
                try {
                    fresh = channel(q, target, true);
                } catch (FileAlreadyExistsException collision) {
                    target = file(UUID.randomUUID());
                    continue;
                }
                byte[] expected;
                try (var out = fresh; var in = channel(dir, source, false)) {
                    var buffer = ByteBuffer.allocate(65536);
                    var digest = digest();
                    while (in.read(buffer) >= 0) {
                        buffer.flip();
                        digest.update(buffer.duplicate());
                        while (buffer.hasRemaining()) out.write(buffer);
                        buffer.clear();
                    }
                    out.force(true);
                    expected = digest.digest();
                }
                try (var copy = channel(q, target, false); var parent = FileChannel.open(QUARANTINE, READ, NOFOLLOW_LINKS)) {
                    if (!MessageDigest.isEqual(expected, hash(copy))) throw new IOException();
                    parent.force(true);
                }
                if (!original.equals(identity(dir, source))) throw new IOException();
                dir.deleteFile(source);
                return;
            }
        }
    }
}
