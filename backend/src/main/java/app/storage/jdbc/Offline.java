package app.storage.jdbc;

import app.storage.config.Recovery;
import app.storage.volume.PairLease;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

public final class Offline {
    private Offline() {}

    public static void check(boolean restore) {
        var ds = new DriverManagerDataSource(System.getenv("DB_URL"), "storage_runtime", System.getenv("DB_PASSWORD"));
        var sql = new JdbcTemplate(ds);
        var client = JdbcClient.create(sql);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        try (var lease = new PairLease(false)) {
            lease.offline();
            if (restore) lease.recoveryMode();
            lease.bind(sql.queryForObject("select volume_id from store_info", UUID.class));
            Recovery.verify(sql, tx, lease, new TreeStore(client), new GrantStore(client, new EventStore(client)), restore);
            if (restore) {
                for (var space : sql.queryForList("select id from workspace order by id", UUID.class)) {
                    tx.executeWithoutResult(_ -> {
                        sql.queryForObject("select id from workspace where id=? for update", UUID.class, space);
                        sql.update("""
                                with closed as (
                                  update api_token set closed_at=clock_timestamp(),close_reason='RESTORE'
                                  where space_id=? and closed_at is null returning space_id,id
                                )
                                insert into audit_event(space_id,op_id,actor,token_id,action,object_id,outcome)
                                select space_id,gen_random_uuid(),'SYSTEM',id,'RESTORE',id,'OK' from closed
                                """, space);
                    });
                }
                if (sql.queryForObject("select exists(select from api_token where closed_at is null)", Boolean.class))
                    throw new IllegalStateException();
            }
        } catch (Exception e) {
            throw new IllegalStateException("Offline verification failed: " + e.getClass().getSimpleName());
        }
    }
}
