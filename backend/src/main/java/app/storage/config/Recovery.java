package app.storage.config;

import app.storage.catalog.*;
import app.storage.identity.Grants;
import app.storage.volume.*;
import java.io.IOException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public record Recovery(JdbcTemplate sql, TransactionTemplate tx, PairLease lease, ObjectsVolume volume,
                Transfers transfers, Grants grants) {
    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException();
    }

    private static void lock(JdbcTemplate sql, UUID space) {
        sql.queryForObject("select id from workspace where id=? for update", UUID.class, space);
    }

    // No HTTP handlers or scheduled jobs run until the lease bean has been created.
    public static void verify(JdbcTemplate sql, TransactionTemplate tx, PairLease lease, Catalog tree, Grants grants, boolean restore)
            throws IOException {
        var live = new HashMap<UUID,ObjectsVolume.Blob>();
        var retired = new HashSet<UUID>();
        require(sql.queryForObject("""
                select not exists(select from app_user u left join workspace w on w.owner_id=u.id where w.id is null)
                """, Boolean.class));
        var spaces = sql.queryForList("select id from workspace order by id", UUID.class);
        for (UUID space : spaces) {
            tx.executeWithoutResult(_ -> {
                lock(sql, space);
                tree.checkUsage(space);
                require(sql.queryForObject("""
                        with recursive reached(id,depth) as (
                          select id,0 from node where space_id=? and id=space_id and parent_id is null and kind='D'
                          union all select n.id,r.depth+1 from reached r join node n
                            on n.space_id=? and n.parent_id=r.id where r.depth<16
                        )
                        select count(*) between 1 and 2001 and count(*)=(select count(*) from node where space_id=?)
                        from reached
                        """, Boolean.class, space, space, space));
                for (String name : sql.queryForList("select name from node where space_id=? and id<>space_id",
                        String.class, space)) require(Names.normalize(name).equals(name));
                require(sql.queryForObject("""
                        select not exists(select from api_token t left join node n
                          on (n.space_id,n.id)=(t.space_id,t.root_id)
                          where t.space_id=? and (t.issued_at>clock_timestamp() or t.expires_at-t.issued_at>interval '7 days'
                          or (t.closed_at is null and (n.kind is distinct from 'D' or t.root_id=t.space_id))))
                        and (select count(*) from api_token where space_id=? and closed_at is null
                             and expires_at>clock_timestamp())<=10
                        """, Boolean.class, space, space));
                require(sql.queryForObject("""
                        select not exists(select from audit_event f left join audit_event a
                          on a.space_id=f.space_id and a.op_id=f.op_id and a.outcome='ADMITTED'
                          where f.space_id=? and ((f.outcome in ('COMPLETED','ABORTED','UNKNOWN') and a.id is null)
                          or (a.id is not null and (f.action<>'DOWNLOAD' or f.outcome in ('DENIED','FAILED')
                              or f.object_id is distinct from a.object_id or f.token_id is distinct from a.token_id))))
                        """, Boolean.class, space));
                sql.query("""
                        select c.id,c.byte_count,c.sha256,c.retired_at is not null,n.id is not null
                        from content_object c left join node n on (n.space_id,n.content_id)=(c.space_id,c.id)
                        where c.space_id=?
                        """, r -> {
                    UUID key = r.getObject(1, UUID.class);
                    require(r.getBoolean(4) != r.getBoolean(5));
                    if (r.getBoolean(4)) retired.add(key);
                    else {
                        require(r.getLong(2) <= 67108864);
                        live.put(key, new ObjectsVolume.Blob(r.getLong(2), r.getBytes(3)));
                    }
                }, space);
            });
        }
        lease.requireHealthy();
        require(EnvironmentHealth.valid(sql, lease));
        var volume = new ObjectsVolume(lease);
        volume.reconcile(live, retired);
        var recovery = new Recovery(sql, tx, lease, volume, new Transfers(), grants);
        for (var row : sql.queryForList("select space_id,id from content_object where retired_at is not null"))
            recovery.clean((UUID) row.get("space_id"), (UUID) row.get("id"));
        for (UUID space : spaces) {
            tx.executeWithoutResult(_ -> {
                lock(sql, space);
                if (!restore) grants.expire(space);
                sql.update("""
                        insert into audit_event(space_id,op_id,actor,token_id,action,object_id,outcome)
                        select space_id,op_id,'SYSTEM',token_id,'DOWNLOAD',object_id,'UNKNOWN'
                        from audit_event a where space_id=? and outcome='ADMITTED' and not exists
                        (select from audit_event f where f.space_id=a.space_id and f.op_id=a.op_id and f.outcome<>'ADMITTED')
                        """, space);
            });
        }
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 2000)
    void collect() {
        try {
            lease.requireHealthy();
            var candidates = sql.queryForList("""
                    select space_id,id from content_object where retired_at is not null order by retired_at,id limit 32
                    """);
            for (var row : candidates) clean((UUID) row.get("space_id"), (UUID) row.get("id"));
        } catch (IOException unsafe) {
            lease.block();
        } catch (RuntimeException unavailable) {
            // Retry from the durable retired set. Never infer absence from a database error.
        }
    }

    private void clean(UUID space, UUID key) throws IOException {
        try {
            boolean eligible = tx.execute(_ -> {
                lock(sql, space);
                lease.requirePair(sql.queryForObject("select volume_id from store_info", UUID.class));
                return sql.queryForObject("""
                        select exists(select from content_object c where c.space_id=? and c.id=?
                        and c.retired_at is not null and not exists
                        (select from node n where (n.space_id,n.content_id)=(c.space_id,c.id)))
                        """, Boolean.class, space, key) && transfers.claim(key);
            });
            if (!eligible) return;
            lease.requireHealthy();
            volume.unlink(key);
            tx.executeWithoutResult(_ -> {
                lock(sql, space);
                require(sql.update("""
                        delete from content_object c where c.space_id=? and c.id=? and c.retired_at is not null
                        and not exists(select from node n where (n.space_id,n.content_id)=(c.space_id,c.id))
                        """, space, key) == 1);
            });
        } finally {
            // Only the single scheduled collector can own a removal claim.
            transfers.release(key);
        }
    }
}
