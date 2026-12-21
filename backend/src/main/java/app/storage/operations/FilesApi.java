package app.storage.operations;

import app.storage.access.*;
import app.storage.audit.Events.*;
import app.storage.catalog.*;
import app.storage.catalog.Catalog.Node;
import app.storage.catalog.Contents.Version;
import app.storage.identity.*;
import app.storage.volume.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class FilesApi {
    private final Storage storage;
    private final Catalog tree;
    private final Contents data;
    private final Sessions sessions;
    private final Grants grants;
    private final Transactions tx;
    private final Transfers transfers;
    private final PairLease lease;
    private final ObjectsVolume volume;
    @Value("${storage.depth}") int depth;
    @Value("${storage.nodes}") int maxNodes;
    @Value("${storage.file-limit}") long maxSize;
    @Value("${storage.transfer-timeout}") Duration timeout;

    FilesApi(Storage storage, Catalog tree, Contents data, Sessions sessions, Grants grants,
             Transactions tx, Transfers transfers, PairLease lease, ObjectsVolume volume) {
        this.storage = storage;
        this.tree = tree;
        this.data = data;
        this.sessions = sessions;
        this.grants = grants;
        this.tx = tx;
        this.transfers = transfers;
        this.lease = lease;
        this.volume = volume;
    }

    private Node file(UUID space, UUID id) {
        Node node = storage.visible(space, id).metadata().node();
        if (!"F".equals(node.kind())) throw new Failure(409, "NOT_FILE");
        return node;
    }

    private record Plan(long generation, Version old, String name) {}

    private Plan plan(Transactions.Context c, UUID target, String input, boolean replace, String match, long size) {
        UUID space = c.space();
        String name = null;
        Version old = null;
        if (replace) {
            Node file = file(space, target);
            c.actor().checkWrite();
            if (match == null) throw new Failure(428, "MATCH_REQUIRED");
            if (!match.matches("\"[a-f0-9]{64}\"")) throw Failure.invalid();
            if (!match.equals(file.etag())) throw new Failure(412, "STALE");
            old = data.current(space, target);
            if (old.revision() == Long.MAX_VALUE) throw new Failure(409, "REVISION_LIMIT");
        } else {
            int level = storage.folder(space, target).depth();
            c.actor().checkWrite();
            name = storage.name(input);
            if (level >= depth) throw new Failure(409, "DEPTH_LIMIT");
            if (tree.count(space) >= maxNodes) throw new Failure(409, "NODE_LIMIT");
            if (data.taken(space, target, name)) throw new Failure(409, "NAME_TAKEN");
        }
        if (size < 0) throw new Failure(411, "LENGTH_REQUIRED");
        if (size > maxSize) throw new Failure(413, "FILE_LIMIT");
        var ws = c.workspace();
        if (size > Long.parseLong(ws.quotaBytes()) - Long.parseLong(ws.usedBytes()) + (old == null ? 0 : old.size()))
            throw new Failure(409, "QUOTA");
        return new Plan(c.generation(), old, name);
    }

    private Transfers.Slot reserve(Actor a, Action action, long size) {
        try {
            return transfers.acquire(a.space(), size, volume);
        } catch (Failure e) {
            tx.denied(a, action, e);
            throw e;
        }
    }

    public Node upload(UUID target, String name, boolean replace, String match, long size, InputStream input) {
        Actor actor = sessions.actor();
        Action action = replace ? Action.REPLACE : Action.CREATE;
        var start = tx.prepare(action, target, c -> plan(c, target, name, replace, match, size));
        UUID key = UUID.randomUUID();
        UUID id = replace ? target : UUID.randomUUID();
        try (var slot = reserve(actor, action, size)) {
            long deadline = System.nanoTime() + timeout.toNanos();
            ObjectsVolume.Blob blob;
            try {
                blob = volume.stage(key, input, size, deadline);
            } catch (Failure e) {
                tx.denied(actor, action, e);
                throw e;
            }
            try {
                return tx.write(action, id, c -> {
                    if (!actor.equals(c.actor())) throw Failure.unauthorized();
                    var now = plan(c, target, name, replace, match, size);
                    if (actor.agent() && start.generation != now.generation) throw new Failure(409, "TREE_CHANGED");
                    if (System.nanoTime() - deadline >= 0) throw new Failure(503, "TIMEOUT");
                    data.publish(c.space(), id, target, now.name, key, blob.size(), blob.digest(), now.old);
                    return storage.visible(c.space(), id).metadata().node();
                });
            } catch (Failure e) {
                // A failed acknowledgement must never trigger deletion of a possibly published object.
                if (!"UNKNOWN_COMMIT".equals(e.code) && tx.discardable(actor, key)) {
                    try { volume.unlink(key); }
                    catch (IOException cleanup) { lease.block(); }
                }
                throw e;
            }
        }
    }

    public void delete(UUID id) {
        var owner = sessions.require();
        tx.change(owner, Action.DELETE, id, () -> {
            UUID space = owner.space();
            if (space.equals(id)) throw Failure.forbidden();
            var node = storage.visible(space, id).metadata().node();
            Version old = null;
            if ("D".equals(node.kind())) grants.detach(space, id);
            else old = data.current(space, id);
            data.delete(space, id, old);
            return null;
        });
    }

    public interface Response { OutputStream start(Node node) throws IOException; }
    private record Candidate(Node node, Version version) {}

    public void download(UUID id, Response response) {
        var actor = sessions.actor();
        long deadline = System.nanoTime() + timeout.toNanos();
        try (var slot = reserve(actor, Action.DOWNLOAD, -1)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                var candidate = tx.prepare(Action.DOWNLOAD, id, c ->
                        new Candidate(file(c.space(), id), data.current(c.space(), id)));
                var v = candidate.version;
                try (var pin = transfers.pin(v.key())) {
                    if (pin == null) continue;
                    FileChannel input;
                    try {
                        input = volume.reader(v.key(), v.size());
                    } catch (IOException missing) {
                        if (!tx.prepare(Action.DOWNLOAD, id, c -> file(c.space(), id).etag().equals(candidate.node.etag())))
                            continue;
                        lease.block();
                        tx.denied(actor, Action.DOWNLOAD, Failure.unavailable());
                        throw Failure.unavailable();
                    }
                    try (input) {
                        UUID op = UUID.randomUUID();
                        try {
                            tx.admit(op, id, c -> {
                                if (!candidate.node.etag().equals(file(c.space(), id).etag()))
                                    throw new Failure(409, "CHANGED");
                            });
                        } catch (Failure e) {
                            if ("CHANGED".equals(e.code)) continue;
                            throw e;
                        }
                        stream(actor, op, candidate, input, response, deadline);
                        return;
                    } catch (IOException e) {
                        lease.block();
                        throw Failure.unavailable();
                    }
                }
            }
            throw new Failure(409, "CHANGED");
        }
    }

    private void stream(Actor actor, UUID op, Candidate candidate, FileChannel input, Response response, long deadline) {
        var node = candidate.node;
        long sent = 0;
        Outcome result = Outcome.ABORTED;
        try {
            var output = response.start(node);
            var buffer = ByteBuffer.allocate(65536);
            var hash = ObjectsVolume.digest();
            long size = candidate.version.size();
            while (sent < size) {
                if (System.nanoTime() - deadline >= 0) throw new IOException();
                buffer.clear().limit((int) Math.min(buffer.capacity(), size - sent));
                int n;
                try { n = input.read(buffer); }
                catch (IOException error) { lease.block(); throw error; }
                if (n <= 0) { lease.block(); throw new IOException(); }
                hash.update(buffer.array(), 0, n);
                if (sent + n == size && !MessageDigest.isEqual(hash.digest(), candidate.version.digest())) {
                    lease.block();
                    throw new IOException();
                }
                output.write(buffer.array(), 0, n);
                sent += n;
            }
            output.flush();
            result = Outcome.COMPLETED;
        } catch (IOException broken) {
            throw Failure.unavailable();
        } finally {
            tx.finish(actor, op, node.id(), result, sent);
        }
    }
}
