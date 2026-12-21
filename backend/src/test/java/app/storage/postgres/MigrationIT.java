package app.storage.postgres;

import app.storage.access.*;
import app.storage.operations.Storage;
import app.storage.volume.PairLease;
import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class MigrationIT {
    enum Drop { BEFORE, AFTER }
    static final ThreadLocal<Integer> skip = ThreadLocal.withInitial(() -> 0);
    static final AtomicReference<Drop> fault = new AtomicReference<>();
    @MockitoBean PairLease lease;
    @Autowired Storage storage;
    @Autowired app.storage.operations.AccessApi access;
    @Autowired app.storage.identity.Bearers bearers;
    @Autowired app.storage.operations.FilesApi files;
    @MockitoBean app.storage.volume.ObjectsVolume volume;
    @Autowired JdbcTemplate runtime;

    private static DriverManagerDataSource source(boolean migration) {
        String ip = System.getenv("AFS_IP");
        assertTrue(ip.matches("[0-9.]+"));
        return new DriverManagerDataSource("jdbc:postgresql://" + ip + ":5432/block_test",
                migration ? "storage_migrator" : "storage_runtime",
                System.getenv(migration ? "MIGRATOR_PASSWORD" : "DB_PASSWORD"));
    }

    @TestConfiguration
    static class Connections {
        @Bean DataSource dataSource() {
            return new DelegatingDataSource(source(false)) {
                @Override public Connection getConnection() throws SQLException {
                    Connection connection = super.getConnection();
                    return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{Connection.class}, (_, method, args) -> {
                                if (method.getName().equals("commit")) {
                                    Drop drop = null;
                                    if (skip.get() > 0) skip.set(skip.get() - 1);
                                    else drop = fault.getAndSet(null);
                                    if (drop != null) {
                                        if (drop == Drop.AFTER) connection.commit();
                                        connection.close();
                                        throw new SQLException("Simulated lost connection", "08006");
                                    }
                                }
                                try {
                                    return method.invoke(connection, args);
                                } catch (InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            });
                }
            };
        }
    }

    @Test void migrateAndResolve(@TempDir Path temp) throws Exception {
        var migrator = source(true);
        var admin = new JdbcTemplate(migrator);
        var original = Path.of("src/main/resources/db/migration/V1__schema.sql");
        var copy = temp.resolve(original.getFileName());
        var ddl = Files.readString(original);
        Files.writeString(copy, ddl.replace("CREATE TABLE node", "SELECT 1/0; CREATE TABLE node"));
        Flyway broken = Flyway.configure().dataSource(migrator).locations("filesystem:" + temp).load();
        assertThrows(FlywayException.class, broken::migrate);
        assertNull(admin.queryForObject("select to_regclass('workspace')::text", String.class));
        Flyway real = Flyway.configure().dataSource(migrator).load();
        assertEquals(3, real.migrate().migrationsExecuted);
        real.validate();
        assertEquals(0, real.migrate().migrationsExecuted);
        Files.writeString(copy, ddl + "\nSELECT 1;\n");
        Files.copy(original.resolveSibling("V2__runtime.sql"), temp.resolve("V2__runtime.sql"));
        assertThrows(FlywayException.class, broken::migrate);
        assertThrows(FlywayException.class, broken::validate);
        assertEquals("storage_runtime", runtime.queryForObject("select current_user", String.class));
        assertEquals(49, admin.queryForObject("""
                select count(*) from information_schema.columns
                where table_schema='public' and table_name<>'flyway_schema_history'
                """, Integer.class));
        for (String command : java.util.List.of("create table bad(id int)", "delete from audit_event",
                "update store_info set volume_id=null", "update api_token set verifier=null", "select * from flyway_schema_history",
                "update workspace set owner_id=null", "update node set space_id=null")) {
            try (var connection = source(false).getConnection(); var st = connection.createStatement()) {
                assertEquals("42501", assertThrows(SQLException.class, () -> st.execute(command)).getSQLState());
            }
        }
        try (var c = source(false).getConnection(); var st = c.createStatement()) {
            c.setAutoCommit(false);
            st.execute("insert into app_user(login,password_hash) values('abc','test')");
            st.execute("insert into workspace(owner_id,quota_bytes) select id,1 from app_user");
            assertEquals("23503", assertThrows(SQLException.class, c::commit).getSQLState());
        }
        assertEquals(0, admin.queryForObject("select count(*) from app_user", Integer.class));

        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        admin.update("insert into store_info default values");
        var user = storage.register("test", UUID.randomUUID().toString(), "local");
        UUID space = admin.queryForObject("select id from workspace", UUID.class);
        var owner = new Owner(user.id(), user.login(), space, Instant.now());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(owner, null, java.util.List.of()));
        try {
            try (var reader = source(false).getConnection(); var st = reader.createStatement()) {
                reader.setAutoCommit(false);
                st.execute("select id from workspace for share");
                assertEquals(space, storage.workspace().rootId());
                assertEquals(503, assertThrows(Failure.class, () -> storage.mkdir(space, "wait")).status);
                reader.rollback();
            }
            assertEquals(0, admin.queryForObject("select count(*) from node where name='wait'", Integer.class));
            fault.set(Drop.BEFORE);
            assertEquals("UNKNOWN_COMMIT", assertThrows(Failure.class, () -> storage.mkdir(space, "before")).code);
            fault.set(Drop.AFTER);
            assertEquals("after", storage.mkdir(space, "after").name());
            assertEquals("after", admin.queryForObject("select name from node where parent_id is not null", String.class));
            assertEquals(1, admin.queryForObject("select count(*) from audit_event where action='MKDIR'", Integer.class));
            UUID folder = admin.queryForObject("select id from node where name='after'", UUID.class);
            // Lose the second COMMIT (publication), never the R transaction of a staged upload.
            org.mockito.Mockito.when(volume.free()).thenReturn(1L << 32);
            org.mockito.Mockito.when(volume.stage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.anyLong()))
                    .thenReturn(new app.storage.volume.ObjectsVolume.Blob(1,
                            java.security.MessageDigest.getInstance("SHA-256").digest(new byte[1])));
            for (Drop point : Drop.values()) {
                skip.set(1);
                fault.set(point);
                var input = new java.io.ByteArrayInputStream(new byte[1]);
                if (point == Drop.BEFORE) {
                    assertEquals("UNKNOWN_COMMIT", assertThrows(Failure.class,
                            () -> files.upload(folder, "lost", false, null, 1, input)).code);
                    assertEquals(0, admin.queryForObject("select count(*) from content_object", Integer.class));
                } else {
                    assertEquals("1", files.upload(folder, "lost", false, null, 1, input).revision());
                    assertEquals(1, admin.queryForObject("select count(*) from content_object", Integer.class));
                    assertEquals(1, admin.queryForObject("select used_bytes from workspace", Integer.class));
                    assertEquals(1, admin.queryForObject("select count(*) from audit_event where action='CREATE'",
                            Integer.class));
                }
            }
            checkAdmission(admin, folder, temp);
            org.mockito.Mockito.verify(volume, org.mockito.Mockito.never()).unlink(org.mockito.ArgumentMatchers.any());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void checkAdmission(JdbcTemplate admin, UUID folder, Path temp) throws Exception {
        UUID file = admin.queryForObject("select id from node where name='lost'", UUID.class);
        var bytes = Files.write(temp.resolve("payload"), new byte[1]);
        org.mockito.Mockito.when(volume.reader(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(1L)))
                .thenAnswer(_ -> java.nio.channels.FileChannel.open(bytes));
        skip.set(1);
        fault.set(Drop.AFTER);
        assertEquals("UNKNOWN_COMMIT", assertThrows(Failure.class,
                () -> files.download(file, _ -> fail("Unconfirmed admission must not send headers"))).code);
        assertEquals(1, admin.queryForObject("select count(*) from audit_event where outcome='ABORTED'", Integer.class));

        fault.set(Drop.AFTER);
        assertEquals("UNKNOWN_COMMIT", assertThrows(Failure.class,
                () -> access.issue(folder, "uncertain", "READ", 60)).code);
        assertEquals("REVOKED", admin.queryForObject("select close_reason from api_token", String.class));

        var issued = access.issue(folder, "download", "READ", 60);
        var actor = bearers.authenticate("Bearer " + issued.secret());
        var context = SecurityContextHolder.getContext();
        var owner = context.getAuthentication();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null, java.util.List.of()));
        var out = new java.io.ByteArrayOutputStream();
        files.download(file, _ -> {
            assertEquals(1, admin.queryForObject(
                    "select count(*) from audit_event where outcome='ADMITTED' and token_id=?", Integer.class, actor.token()));
            context.setAuthentication(owner);
            access.revoke(actor.token());
            fault.set(Drop.AFTER); // terminal COMMIT succeeded, acknowledge by reading the same op_id
            return out;
        });
        assertArrayEquals(new byte[1], out.toByteArray());
        assertEquals(1, admin.queryForObject("select count(*) from audit_event where outcome='COMPLETED'",
                Integer.class));
        assertEquals(0, admin.queryForObject("select count(*) from api_token where closed_at is null", Integer.class));
    }
}
