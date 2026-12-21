package app.storage.operations;

import app.storage.access.*;
import app.storage.audit.Events.Action;
import app.storage.catalog.*;
import app.storage.catalog.Catalog.*;
import app.storage.identity.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class Storage {
    private final Sessions sessions;
    private final Attempts attempts;
    private final Passwords passwords;
    private final Accounts accounts;
    private final Catalog tree;
    private final Transactions transactions;
    private final long quota;
    private final int maxNodes, depth, pageSize, maxPage;

    Storage(Sessions sessions, Attempts attempts, Passwords passwords,
            Accounts accounts, Catalog tree, Transactions transactions,
            @Value("${storage.quota}") long quota, @Value("${storage.nodes}") int maxNodes,
            @Value("${storage.depth}") int depth, @Value("${storage.page-size}") int pageSize,
            @Value("${storage.max-page}") int maxPage) {
        this.sessions = sessions;
        this.attempts = attempts;
        this.passwords = passwords;
        this.accounts = accounts;
        this.tree = tree;
        this.transactions = transactions;
        this.quota = quota;
        this.maxNodes = maxNodes;
        this.depth = depth;
        this.pageSize = pageSize;
        this.maxPage = maxPage;
    }

    public record User(UUID id, String login) {}

    public User register(String input, String password, String address) {
        sessions.guest();
        String login = Passwords.validate(input, password);
        attempts.registration(address);
        String hash = passwords.hash(password);
        var owner = new Owner(UUID.randomUUID(), login, UUID.randomUUID(), null);
        return transactions.change(owner, Action.REGISTER, owner.space(), () -> {
            accounts.create(owner.user(), login, hash, owner.space(), quota);
            return new User(owner.user(), login);
        });
    }

    public Workspace workspace() {
        sessions.require();
        return transactions.prepare(Action.STAT, null, Transactions.Context::workspace);
    }

    Target visible(UUID space, UUID id) {
        Target target = tree.target(space, id, depth, sessions.actor().root());
        if (target == null) throw Failure.hidden();
        return target;
    }

    Target folder(UUID space, UUID id) {
        Target target = visible(space, id);
        if (!"D".equals(target.metadata().node().kind())) throw new Failure(409, "NOT_FOLDER");
        return target;
    }

    public Metadata stat(UUID id) {
        return transactions.read(Action.STAT, id, c -> visible(c.space(), id).metadata());
    }

    String name(String input) {
        try {
            return Names.normalize(input);
        } catch (IllegalArgumentException e) {
            throw Failure.invalid();
        }
    }

    public Page list(UUID id, String after, Integer requested) {
        return transactions.read(Action.LIST, id, c -> {
            var space = c.workspace();
            Target parent = folder(space.rootId(), id);
            int limit = requested == null ? pageSize : requested;
            if (limit < 1 || limit > maxPage) throw Failure.invalid();
            var items = tree.children(space.rootId(), id, after == null ? "" : name(after), limit + 1);
            if (parent.depth() >= depth && !items.isEmpty()) throw Failure.hidden();
            if (items.size() <= limit) return new Page(items, null);
            return new Page(items.subList(0, limit), items.get(limit - 1).name());
        });
    }

    public Node mkdir(UUID parent, String input) {
        UUID id = UUID.randomUUID();
        return transactions.write(Action.MKDIR, id, c -> {
            UUID space = c.space();
            int level = folder(space, parent).depth();
            c.actor().checkWrite();
            if (level >= depth) throw new Failure(409, "DEPTH_LIMIT");
            if (tree.count(space) >= maxNodes) throw new Failure(409, "NODE_LIMIT");
            tree.insert(space, id, parent, name(input));
            return visible(space, id).metadata().node();
        });
    }

    public Node agentRoot() {
        Actor a = sessions.actor();
        if (!a.agent()) throw Failure.forbidden();
        return transactions.read(Action.STAT, a.root(), c -> visible(c.space(), a.root()).metadata().node());
    }

    public Node rename(UUID id, String input) {
        Owner owner = sessions.require();
        return transactions.change(owner, Action.RENAME, id, () -> {
            visible(owner.space(), id);
            if (id.equals(owner.space())) throw Failure.forbidden();
            tree.rename(owner.space(), id, name(input));
            return visible(owner.space(), id).metadata().node();
        });
    }
}
