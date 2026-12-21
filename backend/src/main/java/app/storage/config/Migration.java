package app.storage.config;

import app.storage.volume.PairLease;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class Migration {
    private Migration() {}

    public static void run() {
        var source = new DriverManagerDataSource(System.getenv("DB_URL"), "storage_migrator",
                System.getenv("MIGRATOR_PASSWORD"));
        var sql = new JdbcTemplate(source);
        var flyway = Flyway.configure().dataSource(source).cleanDisabled(true).load();
        try (var lease = new PairLease(true)) {
            if (sql.queryForObject("show server_version_num", Integer.class) / 10000 != 18
                    || !"UTF8".equals(sql.queryForObject("show server_encoding", String.class)))
                throw new IllegalStateException();
            if (lease.fresh) {
                if (sql.queryForObject("""
                        select exists (select from pg_class where relnamespace='public'::regnamespace)
                        """, Boolean.class)) throw new IllegalStateException();
            } else {
                verify(sql, lease);
            }
            flyway.migrate();
            flyway.validate();
            if (lease.fresh) {
                UUID id = sql.queryForObject("insert into store_info default values returning volume_id", UUID.class);
                lease.initialize(id);
            }
            verify(sql, lease);
            lease.layout(sql.queryForObject("select not exists(select from content_object)", Boolean.class));
        } catch (Exception failure) {
            throw new IllegalStateException("Migration or pair verification failed: " + failure.getClass().getSimpleName());
        }
    }

    private static void verify(JdbcTemplate sql, PairLease lease) {
        if (!lease.matches(sql.queryForObject("select volume_id from store_info", UUID.class)))
            throw new IllegalStateException();
    }
}
