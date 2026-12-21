package app.storage.jdbc;

import app.storage.audit.Events;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
record EventStore(JdbcClient sql) implements Events {
    public void append(UUID space, UUID operation, String actor, UUID token, Action action, UUID target,
                       Outcome outcome, String reason, Long bytes) {
        if (sql.sql("""
                insert into audit_event(space_id,op_id,actor,token_id,action,object_id,outcome,reason,transferred)
                values(?,?,?,?,?,?,?,?,?)
                """).params(space, operation, actor, token, action.name(), target, outcome.name(), reason, bytes)
                .update() != 1) throw new IllegalStateException();
    }

    public boolean committed(UUID space, UUID operation, Action action, UUID target, Outcome outcome) {
        return sql.sql("""
                select exists(select from audit_event where space_id=? and op_id=? and action=?
                  and object_id=? and outcome=?)
                """).params(space, operation, action.name(), target, outcome.name()).query(Boolean.class).single();
    }

    public List<Event> history(UUID space, Instant time, Long id, int limit) {
        return sql.sql("""
                select id,op_id,occurred_at,actor,token_id,action,object_id,outcome,reason,transferred
                from audit_event where space_id=? and (occurred_at,id)<(coalesce(?::timestamptz,'infinity'),?)
                order by occurred_at desc,id desc limit ?
                """).params(space, time == null ? null : Timestamp.from(time), id, limit)
                .query((r, _) -> new Event(r.getString(1), r.getObject(2, UUID.class), r.getTimestamp(3).toInstant(),
                        r.getString(4), r.getObject(5, UUID.class), r.getString(6), r.getObject(7, UUID.class),
                        r.getString(8), r.getString(9), r.getString(10))).list();
    }
}
