package app.storage.audit;

import java.time.Instant;
import java.util.*;

public interface Events {
    enum Action { REGISTER, MKDIR, RENAME, CREATE, REPLACE, DELETE, MOVE, ISSUE, REVOKE, EXPIRE,
        ROOT_GONE, RESTORE, LIST, STAT, DOWNLOAD, HISTORY, TOKENS }
    enum Outcome { OK, DENIED, FAILED, ADMITTED, COMPLETED, ABORTED, UNKNOWN }
    record Event(String id, UUID opId, Instant occurredAt, String actor, UUID tokenId,
                 String action, UUID objectId, String outcome, String reason, String transferred) {}

    void append(UUID space, UUID operation, String actor, UUID token, Action action, UUID target,
                Outcome outcome, String reason, Long bytes);
    boolean committed(UUID space, UUID operation, Action action, UUID target, Outcome outcome);
    List<Event> history(UUID space, Instant time, Long id, int limit);
}
