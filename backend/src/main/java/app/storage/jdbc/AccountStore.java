package app.storage.jdbc;

import app.storage.identity.Accounts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
record AccountStore(JdbcClient sql) implements Accounts {
    public Optional<Account> find(String login) {
        return sql.sql("""
                select u.id, w.id, u.password_hash from app_user u
                join workspace w on w.owner_id=u.id where u.login=?
                """).param(login).query((r, _) -> new Account(r.getObject(1, UUID.class),
                        r.getObject(2, UUID.class), r.getString(3))).optional();
    }

    public void create(UUID id, String login, String hash, UUID space, long quota) {
        sql.sql("insert into app_user(id,login,password_hash) values(?,?,?)").params(id, login, hash).update();
        sql.sql("insert into workspace(id,owner_id,quota_bytes) values(?,?,?)").params(space, id, quota).update();
        sql.sql("insert into node(space_id,id,kind,name) values(?,?,'D','')").params(space, space).update();
    }
}
