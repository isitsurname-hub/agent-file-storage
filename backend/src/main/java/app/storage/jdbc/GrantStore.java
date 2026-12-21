package app.storage.jdbc;

import app.storage.access.*;
import app.storage.audit.Events;
import app.storage.audit.Events.*;
import app.storage.identity.Grants;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
record GrantStore(JdbcClient sql, Events events) implements Grants {
    // Bootstrap by globally unique public ID. No object access until the verifier and Q01/Q13 pass.
    public Credential find(UUID id) {
        return sql.sql("""
                select w.owner_id,w.id,t.root_id,t.mode,t.verifier from api_token t
                join workspace w on w.id=t.space_id where t.id=?
                """).param(id).query((r, _) -> new Credential(new Actor(
                        new Owner(r.getObject(1, UUID.class), null, r.getObject(2, UUID.class), null),
                        id, r.getObject(3, UUID.class), "READ_WRITE".equals(r.getString(4))), r.getBytes(5)))
                .optional().orElse(null);
    }

    public long generation(UUID space) {
        return sql.sql("select generation from workspace where id=?").param(space).query(Long.class).single();
    }

    public boolean valid(Actor a, long generation, boolean write) {
        return sql.sql("""
                with moment as materialized (select clock_timestamp() as ts)
                select exists(select from api_token t join workspace w on w.id=t.space_id cross join moment m
                where t.space_id=? and t.id=? and t.root_id=? and t.mode=? and (not ? or t.mode='READ_WRITE')
                and t.closed_at is null and t.issued_at<=m.ts and m.ts<t.expires_at and w.generation=?)
                """).params(a.space(), a.token(), a.root(), a.writable() ? "READ_WRITE" : "READ", write, generation)
                .query(Boolean.class).single();
    }

    public int active(UUID space) {
        return sql.sql("select count(*) from api_token where space_id=? and closed_at is null")
                .param(space).query(Integer.class).single();
    }

    private static Token token(ResultSet r, int row) throws SQLException {
        return new Token(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3),
                r.getString(4), r.getTimestamp(5).toInstant(), r.getTimestamp(6).toInstant(), r.getString(7));
    }

    public Token issue(UUID space, UUID id, UUID root, String label, String mode, byte[] digest, int ttl) {
        return sql.sql("""
                with m as materialized (select clock_timestamp() ts)
                insert into api_token(space_id,id,root_id,label,mode,verifier,issued_at,expires_at)
                select ?,?,?,?,?,?,ts,ts+make_interval(secs=>?) from m
                returning id,root_id,label,mode,issued_at,expires_at,'ACTIVE'
                """).params(space, id, root, label, mode, digest, ttl).query(GrantStore::token).single();
    }

    public List<Token> tokens(UUID space, Instant time, UUID id, int limit) {
        return sql.sql("""
                select id,root_id,label,mode,issued_at,expires_at,
                  coalesce(close_reason,case when expires_at<=clock_timestamp() then 'EXPIRED' else 'ACTIVE' end)
                from api_token where space_id=? and (issued_at,id)<(coalesce(?::timestamptz,'infinity'),?)
                order by issued_at desc,id desc limit ?
                """).params(space, time == null ? null : Timestamp.from(time), id, limit).query(GrantStore::token).list();
    }

    public boolean closed(UUID space, UUID id) {
        return !sql.sql("select closed_at is null from api_token where space_id=? and id=?")
                .params(space, id).query(Boolean.class).optional().orElseThrow(Failure::hidden);
    }

    public boolean revoke(UUID space, UUID id) {
        if (closed(space, id)) return false;
        return close(space, id, "REVOKED", "OWNER");
    }

    private boolean close(UUID space, UUID id, String reason, String actor) {
        String result = sql.sql("""
                with m as materialized (select clock_timestamp() ts)
                update api_token set closed_at=m.ts,close_reason=case when expires_at<=m.ts then 'EXPIRED' else ? end
                from m where space_id=? and id=? and closed_at is null returning close_reason
                """).params(reason, space, id).query(String.class).single();
        Action action = switch (result) {
            case "EXPIRED" -> Action.EXPIRE;
            case "ROOT_GONE" -> Action.ROOT_GONE;
            default -> Action.REVOKE;
        };
        events.append(space, UUID.randomUUID(), action == Action.EXPIRE ? "SYSTEM" : actor,
                id, action, id, Outcome.OK, null, null);
        return true;
    }

    public void expire(UUID space) {
        for (var id : sql.sql("""
                select id from api_token where space_id=? and closed_at is null
                and expires_at<=clock_timestamp() order by id
                """).param(space).query(UUID.class).list()) close(space, id, "EXPIRED", "SYSTEM");
    }

    public void detach(UUID space, UUID folder) {
        for (var id : sql.sql("""
                select id from api_token where space_id=? and root_id=? and closed_at is null order by id
                """).params(space, folder).query(UUID.class).list()) close(space, id, "ROOT_GONE", "OWNER");
        sql.sql("update api_token set root_id=null where space_id=? and root_id=? and closed_at is not null")
                .params(space, folder).update();
    }
}
