package app.storage.volume;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

public final class PairLease implements AutoCloseable {
    private static final Path ROOT = Path.of("/private");
    private static final Path LOCK = ROOT.resolve("owner.lock");
    private static final Path MARKER = ROOT.resolve("marker");
    private final FileChannel channel;
    private final FileLock lock;
    public final boolean fresh;
    private volatile boolean blocked;
    private UUID expected;
    private boolean restoring, offline;

    public void offline() { offline = true; }

    public void recoveryMode() {
        if (!Files.isRegularFile(Path.of("/run/tls/restoring"), NOFOLLOW_LINKS)) throw new IllegalStateException();
        restoring = true;
    }

    public void bind(UUID id) {
        expected = id;
        requireHealthy();
    }

    public void requirePair(UUID database) {
        if (!expected.equals(database)) block();
        requireHealthy();
    }

    public void block() { blocked = true; }

    public void requireHealthy() {
        if (blocked || !matches(expected) || !Files.notExists(ROOT.resolve("restoring"), NOFOLLOW_LINKS)
                || (!offline && !Files.notExists(Path.of("/run/tls/maintenance"), NOFOLLOW_LINKS))
                || (!restoring && !Files.notExists(Path.of("/run/tls/restoring"), NOFOLLOW_LINKS))) {
            block();
            throw app.storage.access.Failure.unavailable();
        }
    }

    public void layout(boolean empty) throws IOException {
        var objects = ROOT.resolve("objects");
        var quarantine = ROOT.resolve("quarantine");
        if (empty && Files.notExists(objects, NOFOLLOW_LINKS) && Files.notExists(quarantine, NOFOLLOW_LINKS)) {
            directory(objects, 0750, 0);
            directory(quarantine, 0700, 10001);
            for (int i = 0; i < 256; i++)
                directory(objects.resolve("%02x".formatted(i)), 0700, 10001);
        }
    }

    private static void directory(Path path, int mode, int uid) throws IOException {
        Files.createDirectory(path);
        protect(path, mode);
        Files.setAttribute(path, "unix:uid", uid, NOFOLLOW_LINKS);
    }

    private static void protect(Path path, int mode) throws IOException {
        Files.setAttribute(path, "unix:gid", 10001, NOFOLLOW_LINKS);
        Files.setAttribute(path, "unix:mode", mode, NOFOLLOW_LINKS);
    }

    private static void check(Path path, int mode) throws IOException {
        var attrs = Files.readAttributes(path, "unix:uid,gid,mode,nlink", NOFOLLOW_LINKS);
        if (!attrs.get("uid").equals(0) || !attrs.get("gid").equals(10001)
                || !attrs.get("mode").equals(mode)
                || (!path.equals(ROOT) && !attrs.get("nlink").equals(1))) {
            throw new IOException("Unsafe volume metadata");
        }
    }

    // Only the offline initializer may set up a completely empty mount.
    public PairLease(boolean initialize) throws IOException {
        try (var entries = Files.newDirectoryStream(ROOT)) {
            if (!(entries instanceof SecureDirectoryStream<?>) || Files.isSymbolicLink(ROOT))
                throw new IOException("Unsupported mount");
            fresh = initialize && !entries.iterator().hasNext();
        }
        if (fresh) {
            Files.createFile(LOCK);
            protect(ROOT, 0750);
            protect(LOCK, 0660);
        }
        check(ROOT, 040750);
        check(LOCK, 0100660);
        channel = FileChannel.open(LOCK, Set.of(WRITE, NOFOLLOW_LINKS));
        try {
            lock = channel.tryLock();
            if (lock == null) throw new IOException("Volume busy");
        } catch (Exception e) {
            channel.close();
            throw e;
        }
    }

    public void initialize(UUID id) throws IOException {
        if (!fresh) throw new IllegalStateException();
        Files.writeString(MARKER, id.toString(), CREATE_NEW, WRITE, SYNC, NOFOLLOW_LINKS);
        protect(MARKER, 0440);
        try (var dir = FileChannel.open(ROOT, READ)) {
            dir.force(true);
        }
    }

    public boolean matches(UUID id) {
        try {
            check(ROOT, 040750);
            check(LOCK, 0100660);
            check(MARKER, 0100440);
            try (var in = Files.newInputStream(MARKER, READ, NOFOLLOW_LINKS)) {
                return lock.isValid() && java.util.Arrays.equals(in.readNBytes(37),
                        id.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
        } catch (IOException e) {
            return false;
        }
    }

    @Override public void close() throws IOException {
        channel.close();
    }
}
