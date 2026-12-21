package app.storage.operations;

import app.storage.access.*;
import app.storage.audit.Events;
import app.storage.audit.Events.*;
import app.storage.catalog.Catalog;
import app.storage.identity.*;
import app.storage.volume.PairLease;
import java.util.UUID;
import java.util.function.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class Transactions {
    record Context(Actor actor, Catalog.Workspace workspace, long generation) {
        UUID space() { return actor.space(); }
    }

    private final TransactionTemplate tx;
    private final Catalog tree;
    private final Events audit;
    private final Sessions sessions;
    private final Grants grants;
    private final PairLease lease;

    Transactions(PlatformTransactionManager manager, Catalog tree, Events audit, Sessions sessions,
                 Grants grants, PairLease lease) {
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tree = tree;
        this.audit = audit;
        this.sessions = sessions;
        this.grants = grants;
        this.lease = lease;
    }

    private Catalog.Workspace lock(Owner owner, boolean write) {
        var space = tree.lock(owner.space(), owner.user(), write);
        if (space == null) throw Failure.unauthorized();
        lease.requirePair(tree.volumeId());
        return space;
    }

    boolean discardable(Actor a, UUID key) {
        try {
            return Boolean.TRUE.equals(tx.execute(_ -> {
                lock(a.owner(), true);
                return tree.unlinked(a.space(), key);
            }));
        } catch (RuntimeException unavailable) {
            return false; // leave for startup reconciliation
        }
    }

    private void verify(Context c, boolean write) {
        lease.requireHealthy();
        if (!c.actor.equals(sessions.actor())) throw Failure.unauthorized();
        if (c.actor.agent() && !grants.valid(c.actor, c.generation, write)) throw Failure.unauthorized();
    }

    <T> T read(Action action, UUID id, Function<Context,T> work) {
        var a = sessions.actor();
        return run(a, UUID.randomUUID(), action, id, false, a.agent() ? Outcome.OK : null, work);
    }

    <T> T prepare(Action action, UUID id, Function<Context,T> work) {
        return run(sessions.actor(), UUID.randomUUID(), action, id, false, null, work);
    }

    <T> T runList(Owner owner, Action action, Supplier<T> work) {
        return run(Actor.browser(owner), UUID.randomUUID(), action, null, true, null, _ -> {
            grants.expire(owner.space());
            return work.get();
        });
    }

    <T> T change(Owner owner, Action action, UUID id, Supplier<T> work) {
        if (action == Action.REGISTER) sessions.guest();
        else if (!owner.equals(sessions.require())) throw Failure.forbidden();
        return run(Actor.browser(owner), UUID.randomUUID(), action, id, true,
                action == Action.REVOKE ? null : Outcome.OK, _ -> work.get());
    }

    <T> T write(Action action, UUID id, Function<Context,T> work) {
        return run(sessions.actor(), UUID.randomUUID(), action, id, true, Outcome.OK, work);
    }

    void admit(UUID op, UUID id, Consumer<Context> check) {
        run(sessions.actor(), op, Action.DOWNLOAD, id, false, Outcome.ADMITTED, c -> {
            check.accept(c);
            return null;
        });
    }

    private <T> T run(Actor a, UUID op, Action action, UUID id, boolean write, Outcome outcome,
                      Function<Context,T> work) {
        boolean registration = action == Action.REGISTER;
        class Pending { T result; boolean committing; }
        var pending = new Pending();
        try {
            return tx.execute(_ -> {
                lease.requireHealthy();
                Context c = null;
                if (!registration) {
                    var ws = lock(a.owner(), write);
                    c = new Context(a, ws, grants.generation(a.space()));
                    verify(c, false);
                }
                try {
                    pending.result = work.apply(c);
                } catch (DuplicateKeyException conflict) {
                    throw new Failure(409, registration ? "LOGIN_TAKEN" : "NAME_TAKEN");
                }
                if (outcome != null) append(a, op, action, id, outcome, null, null);
                if (registration) lease.requirePair(tree.volumeId());
                else verify(c, write);
                pending.committing = true;
                return pending.result;
            });
        } catch (RuntimeException error) {
            if (pending.committing) {
                if (outcome == null && action != Action.REVOKE) throw Failure.unavailable();
                try {
                    boolean recorded = Boolean.TRUE.equals(tx.execute(_ -> {
                        lock(a.owner(), true);
                        lease.requireHealthy();
                        if (action == Action.ISSUE) {
                            if (audit.committed(a.space(), op, action, id, Outcome.OK)) grants.revoke(a.space(), id);
                            return false; // never disclose a key after an uncertain issue
                        }
                        if (action == Action.REVOKE) {
                            if (!grants.closed(a.space(), id)) throw Failure.unavailable();
                            return true;
                        }
                        tree.checkUsage(a.space());
                        return audit.committed(a.space(), op, action, id, outcome);
                    }));
                    if (recorded && outcome == Outcome.ADMITTED) finish(a, op, id, Outcome.ABORTED, 0);
                    else if (recorded) return pending.result;
                } catch (RuntimeException unresolved) {
                    lease.block();
                }
                throw new Failure(503, "UNKNOWN_COMMIT");
            }
            Failure failure = error instanceof Failure f ? f : Failure.unavailable();
            boolean failedRevoke = action == Action.REVOKE && failure.status >= 500;
            if (failedRevoke) {
                lease.block();
                throw new Failure(503, "REVOCATION_UNCONFIRMED");
            }
            if (!registration && action != Action.HISTORY && (write || a.agent() || action == Action.DOWNLOAD))
                denied(a, action, failure);
            throw failure;
        }
    }

    private void append(Actor a, UUID op, Action action, UUID id, Outcome outcome, String reason, Long bytes) {
        audit.append(a.space(), op, a.agent() ? "TOKEN" : "OWNER", action == Action.ISSUE ? id : a.token(),
                action, id, outcome, reason, bytes);
    }

    void denied(Actor a, Action action, Failure failure) {
        try {
            tx.executeWithoutResult(_ -> {
                lock(a.owner(), true);
                if (a.agent() && failure.status == 401) grants.expire(a.space());
                append(a, UUID.randomUUID(), action, null, failure.status < 500 ? Outcome.DENIED : Outcome.FAILED,
                        failure.code, null);
            });
        } catch (RuntimeException unavailable) {
            throw Failure.unavailable();
        }
    }

    void finish(Actor a, UUID op, UUID id, Outcome outcome, long bytes) {
        try {
            tx.executeWithoutResult(_ -> {
                lock(a.owner(), true);
                append(a, op, Action.DOWNLOAD, id, outcome, null, bytes);
            });
        } catch (RuntimeException unknown) {
            try {
                tx.executeWithoutResult(_ -> {
                    lock(a.owner(), true);
                    if (!audit.committed(a.space(), op, Action.DOWNLOAD, id, outcome))
                        append(a, op, Action.DOWNLOAD, id, outcome, null, bytes);
                });
            } catch (RuntimeException unresolved) {
                lease.block(); // Startup closes orphan admissions only after exclusive ownership.
            }
        }
    }
}
