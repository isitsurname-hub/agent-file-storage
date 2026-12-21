package app.storage.jdbc;

import app.storage.catalog.Contents;
import app.storage.access.Failure;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
record ContentStore(JdbcClient sql) implements Contents {
    public Version current(UUID space, UUID id) {
        return sql.sql("""
                select c.id,n.revision,c.byte_count,c.sha256 from node n join content_object c
                on (c.space_id,c.id)=(n.space_id,n.content_id)
                where n.space_id=? and n.id=? and c.retired_at is null
                """).params(space, id).query((r, _) -> new Version(r.getObject(1, UUID.class),
                        r.getLong(2), r.getLong(3), r.getBytes(4))).single();
    }

    public boolean taken(UUID space, UUID parent, String name) {
        return sql.sql("select exists(select from node where space_id=? and parent_id=? and name=?)")
                .params(space, parent, name).query(Boolean.class).single();
    }

    private static void one(int changed) {
        if (changed != 1) throw new IllegalStateException();
    }

    public void publish(UUID space, UUID id, UUID parent, String name, UUID key, long size, byte[] hash, Version old) {
        one(sql.sql("insert into content_object(space_id,id,byte_count,sha256) values(?,?,?,?)")
                .params(space, key, size, hash).update());
        if (old == null) {
            one(sql.sql("""
                    insert into node(space_id,id,parent_id,name,kind,content_id,revision)
                    values(?,?,?,?,'F',?,1)
                    """).params(space, id, parent, name, key).update());
        } else {
            one(sql.sql("""
                    update node set content_id=?, revision=revision+1, modified_at=clock_timestamp()
                    where space_id=? and id=? and kind='F' and revision=? and content_id=?
                    """).params(key, space, id, old.revision(), old.key()).update());
        }
        account(space, old, size);
    }

    private void account(UUID space, Version old, long size) {
        long previous = old == null ? 0 : old.size();
        if (sql.sql("""
                update workspace set used_bytes=used_bytes-?+?
                where id=? and used_bytes>=? and ?<=quota_bytes-(used_bytes-?)
                """).params(previous, size, space, previous, size, previous).update() != 1)
            throw new Failure(409, "QUOTA");
        if (old != null)
            one(sql.sql("""
                    update content_object set retired_at=clock_timestamp()
                    where space_id=? and id=? and retired_at is null
                    """).params(space, old.key()).update());
    }

    public void delete(UUID space, UUID id, Version old) {
        if (sql.sql("""
                delete from node n where space_id=? and id=? and id<>space_id and not exists
                (select from node c where c.space_id=n.space_id and c.parent_id=n.id)
                """).params(space, id).update() != 1) throw new Failure(409, "NOT_EMPTY");
        if (old != null) account(space, old, 0);
    }
}
