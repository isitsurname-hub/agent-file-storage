package app.storage.operations;

import app.storage.access.*;
import app.storage.audit.Events;
import app.storage.audit.Events.*;
import app.storage.identity.*;
import app.storage.identity.Grants.Token;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class AccessApi {
    private final Storage storage;
    private final Sessions sessions;
    private final Grants grants;
    private final Bearers bearers;
    private final Events audit;
    private final Transactions tx;
    @Value("${storage.token-limit}") int maximum;
    @Value("${storage.token-max}") int lifetime;
    @Value("${storage.token-default}") int standard;
    @Value("${storage.page-size}") int pageSize;
    @Value("${storage.max-page}") int maxPage;

    AccessApi(Storage storage, Sessions sessions, Grants grants, Bearers bearers, Events audit, Transactions tx) {
        this.storage = storage;
        this.sessions = sessions;
        this.grants = grants;
        this.bearers = bearers;
        this.audit = audit;
        this.tx = tx;
    }

    public record Issued(Token token, String secret) {
        @Override public String toString() { return "Issued"; }
    }
    public record Cursor(Instant beforeTime, String beforeId) {}
    public record Page<T>(List<T> items, Cursor next) {}

    public Issued issue(UUID root, String label, String mode, Integer ttl) {
        var owner = sessions.require();
        var key = bearers.generate();
        return tx.change(owner, Action.ISSUE, key.id(), () -> {
            storage.folder(owner.space(), root);
            if (owner.space().equals(root)) throw Failure.forbidden();
            int seconds = ttl == null ? standard : ttl;
            if (seconds < 1 || seconds > lifetime || !("READ".equals(mode) || "READ_WRITE".equals(mode))
                    || label == null || label.codePointCount(0, label.length()) > 64 || label.isBlank()
                    || label.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE))
                throw Failure.invalid();
            grants.expire(owner.space());
            if (grants.active(owner.space()) >= maximum) throw new Failure(409, "TOKEN_LIMIT");
            return new Issued(grants.issue(owner.space(), key.id(), root, label, mode, key.verifier(), seconds),
                    key.secret());
        });
    }

    public void revoke(UUID id) {
        var owner = sessions.require();
        tx.change(owner, Action.REVOKE, id, () -> grants.revoke(owner.space(), id));
    }

    private int limit(Integer requested, Instant before, Object id) {
        int n = requested == null ? pageSize : requested;
        if (n < 1 || n > maxPage || (before == null) != (id == null)) throw Failure.invalid();
        return n;
    }

    public Page<Token> tokens(Instant before, UUID id, Integer requested) {
        var owner = sessions.require();
        int n = limit(requested, before, id);
        return tx.runList(owner, Action.TOKENS, () -> {
            var items = grants.tokens(owner.space(), before, id, n + 1);
            if (items.size() <= n) return new Page<>(items, null);
            var last = items.get(n - 1);
            return new Page<>(items.subList(0, n), new Cursor(last.issuedAt(), last.id().toString()));
        });
    }

    public Page<Event> history(Instant before, Long id, Integer requested) {
        var owner = sessions.require();
        int n = limit(requested, before, id);
        if (id != null && id < 0) throw Failure.invalid();
        return tx.runList(owner, Action.HISTORY, () -> {
            var items = audit.history(owner.space(), before, id, n + 1);
            if (items.size() <= n) return new Page<>(items, null);
            var last = items.get(n - 1);
            return new Page<>(items.subList(0, n), new Cursor(last.occurredAt(), last.id()));
        });
    }

    public void forbidden(String method, String path) {
        Actor a = sessions.actor();
        if (!a.agent()) throw Failure.forbidden();
        Action action = switch (method) {
            case "PATCH" -> Action.RENAME;
            case "DELETE" -> Action.DELETE;
            default -> path.endsWith("/move") || path.endsWith("/move-preview") ? Action.MOVE : Action.STAT;
        };
        tx.prepare(action, null, _ -> { throw Failure.forbidden(); });
    }
}
