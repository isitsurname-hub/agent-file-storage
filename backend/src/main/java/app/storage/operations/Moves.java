package app.storage.operations;

import app.storage.access.*;
import app.storage.audit.Events.Action;
import app.storage.catalog.*;
import app.storage.catalog.Catalog.*;
import app.storage.identity.Sessions;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class Moves {
    private final Transactions tx;
    private final Catalog tree;
    private final Storage storage;
    private final Sessions sessions;
    private final Contents data;
    @Value("${storage.depth}") int depth;
    @Value("${storage.previews}") int limit;
    @Value("${storage.preview-timeout}") Duration lifetime;

    Moves(Transactions tx, Catalog tree, Storage storage, Sessions sessions, Contents data) {
        this.tx = tx;
        this.tree = tree;
        this.storage = storage;
        this.sessions = sessions;
        this.data = data;
    }

    public record Preview(UUID previewId, Instant expiresAt, List<UUID> gained, List<UUID> lost, List<UUID> following) {}
    private record Plan(Owner owner, UUID source, UUID old, UUID dest, String from, String to,
                        long generation, List<Effect> effects) {
        List<UUID> group(String direction) {
            return effects.stream().filter(e -> e.direction().equals(direction)).map(Effect::token).toList();
        }
    }
    private record Entry(Plan plan, Instant until) {}
    public static final class Book {
        private final LinkedHashMap<UUID,Entry> entries = new LinkedHashMap<>();
        private synchronized Entry consume(UUID key) { return entries.remove(key); }
        private synchronized Preview remember(Plan plan, Duration lifetime, int limit) {
            Instant now = Instant.now();
            entries.values().removeIf(entry -> !now.isBefore(entry.until));
            if (entries.size() >= limit) entries.pollFirstEntry();
            var id = UUID.randomUUID();
            Instant until = now.plus(lifetime);
            entries.put(id, new Entry(plan, until));
            return new Preview(id, until, plan.group("GAIN"), plan.group("LOSE"), plan.group("FOLLOW"));
        }
    }
    public static final class Changed extends Failure {
        public final Preview preview;
        Changed(Preview preview) {
            super(409, "PREVIEW_CHANGED");
            this.preview = preview;
        }
    }

    private Plan plan(Transactions.Context c, UUID id, UUID dest) {
        UUID space = c.space();
        if (space.equals(id)) throw Failure.forbidden();
        Target source = storage.visible(space, id);
        var folder = storage.folder(space, dest);
        UUID old = tree.parent(space, id);
        storage.folder(space, old);
        String from = source.metadata().path();
        String to = folder.metadata().path();
        if (to.equals(from) || to.startsWith(from + "/")) throw new Failure(409, "CYCLE");
        int height = tree.height(space, id, depth);
        if (source.depth() + height > depth || folder.depth() + 1 + height > depth)
            throw new Failure(409, "DEPTH_LIMIT");
        String name = storage.name(source.metadata().node().name());
        if (!old.equals(dest) && data.taken(space, dest, name)) throw new Failure(409, "NAME_TAKEN");
        return new Plan(c.actor().owner(), id, old, dest, from, to, c.generation(),
                tree.effects(space, id, old, dest, depth));
    }

    public Preview preview(UUID id, UUID dest, Book book) {
        sessions.require();
        return book.remember(tx.prepare(Action.MOVE, id, c -> plan(c, id, dest)), lifetime, limit);
    }

    public Node move(UUID id, UUID key, Book book) {
        Owner owner = sessions.require();
        Entry previous = book.consume(key);
        return tx.write(Action.MOVE, id, c -> {
            if (previous == null || !owner.equals(previous.plan.owner) || !id.equals(previous.plan.source))
                throw new Failure(409, "PREVIEW_REQUIRED");
            Plan actual = plan(c, id, previous.plan.dest);
            if (!actual.equals(previous.plan) || !Instant.now().isBefore(previous.until))
                throw new Changed(book.remember(actual, lifetime, limit));
            if (!actual.old.equals(actual.dest)) tree.move(c.space(), id, actual.old, actual.dest);
            return storage.visible(c.space(), id).metadata().node();
        });
    }
}
