package app.storage.jdbc;

import app.storage.catalog.Catalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
final class TreeStore implements Catalog {
    private static final String NODE = """
            select n.id,n.name,n.kind,n.modified_at,n.revision,n.content_id,c.byte_count,c.retired_at
            from node n left join content_object c on (c.space_id,c.id)=(n.space_id,n.content_id)
            where n.space_id=? and
            """;
    private final String ancestors, branch, effects;
    private final JdbcClient sql;

    TreeStore(JdbcClient sql) throws IOException {
        this.sql = sql;
        branch = new ClassPathResource("branch.sql").getContentAsString(StandardCharsets.UTF_8);
        effects = new ClassPathResource("effects.sql").getContentAsString(StandardCharsets.UTF_8);
        ancestors = new ClassPathResource("target.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    public Workspace lock(UUID space, UUID user, boolean write) {
        return sql.sql("select id,used_bytes,quota_bytes from workspace where id=? and owner_id=? "
                        + (write ? "for update" : "for share"))
                .params(space, user).query((r, _) -> new Workspace(r.getObject(1, UUID.class),
                        r.getString(2), r.getString(3))).optional().orElse(null);
    }

    public Target target(UUID space, UUID id, int maxDepth, UUID anchor) {
        var path = sql.sql(ancestors).param("space", space).param("anchor", anchor)
                .param("target", id).param("max_depth", maxDepth).query().singleRow();
        if (!Boolean.TRUE.equals(path.get("valid_tree")) || !Boolean.TRUE.equals(path.get("in_scope")))
            return null;
        Node node = sql.sql(NODE + "n.id=?").params(space, id).query(TreeStore::map).single();
        String relative = Objects.toString(path.get("relative_path"), "");
        return new Target(new Metadata(node, relative), (int) path.get("depth"));
    }

    public List<Node> children(UUID space, UUID folder, String after, int limit) {
        return sql.sql(NODE + "n.parent_id=? and n.name>? order by n.name limit ?")
                .params(space, folder, after, limit).query(TreeStore::map).list();
    }

    public UUID volumeId() {
        return sql.sql("select volume_id from store_info").query(UUID.class).single();
    }

    public boolean unlinked(UUID space, UUID key) {
        return sql.sql("""
                select not exists(select from content_object where space_id=? and id=?)
                  and not exists(select from node where space_id=? and content_id=?)
                """).params(space, key, space, key).query(Boolean.class).single();
    }

    public void checkUsage(UUID space) {
        if (!sql.sql("""
                select used_bytes=coalesce(sum(c.byte_count),0)
                  and count(n.id)=count(c.id) and count(c.retired_at)=0
                from workspace w left join node n on n.space_id=w.id and n.kind='F'
                left join content_object c on (c.space_id,c.id)=(n.space_id,n.content_id)
                where w.id=? group by used_bytes
                """).param(space).query(Boolean.class).single()) throw new IllegalStateException();
    }

    public int count(UUID space) {
        return sql.sql("select count(*) from node where space_id=? and id<>space_id")
                .param(space).query(Integer.class).single();
    }

    public void insert(UUID space, UUID id, UUID parent, String name) {
        if (sql.sql("insert into node(space_id,id,parent_id,name,kind) values(?,?,?,?,'D')")
                .params(space, id, parent, name).update() != 1) throw new IllegalStateException();
    }

    public UUID parent(UUID space, UUID id) {
        return sql.sql("select parent_id from node where space_id=? and id=?")
                .params(space, id).query(UUID.class).single();
    }

    public int height(UUID space, UUID source, int depth) {
        var result = sql.sql(branch).param("space", space).param("source", source).param("max_depth", depth)
                .query().singleRow();
        if (!"OK".equals(result.get("status"))) throw new IllegalStateException();
        return (int) result.get("height");
    }

    public List<Effect> effects(UUID space, UUID source, UUID old, UUID dest, int depth) {
        return sql.sql(effects).param("space", space).param("source", source).param("old_parent", old)
                .param("dest", dest).param("max_depth", depth).query((r, _) -> {
                    if ("INVALID_TREE".equals(r.getString(3))) throw new IllegalStateException();
                    return new Effect(r.getObject(1, UUID.class), r.getString(2), r.getString(3));
                }).list();
    }

    public void move(UUID space, UUID source, UUID old, UUID dest) {
        if (sql.sql("""
                update node set parent_id=?,modified_at=clock_timestamp()
                where space_id=? and id=? and id<>space_id and parent_id=? and parent_id<>?
                """).params(dest, space, source, old, dest).update() != 1
                || sql.sql("update workspace set generation=generation+1 where id=?")
                .param(space).update() != 1) throw new IllegalStateException();
    }

    public void rename(UUID space, UUID id, String name) {
        if (sql.sql("""
                update node set name=?,modified_at=clock_timestamp()
                where space_id=? and id=? and parent_id is not null
                """).params(name, space, id).update() != 1) throw new IllegalStateException();
    }

    private static Node map(ResultSet r, int row) throws SQLException {
        UUID id = r.getObject("id", UUID.class);
        String revision = r.getString("revision");
        String bytes = r.getString("byte_count");
        String tag = null;
        if (revision != null) {
            if (bytes == null || r.getObject("retired_at") != null) throw new IllegalStateException();
            String key = id + ":" + revision + ":" + r.getString("content_id");
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
                tag = '"' + HexFormat.of().formatHex(digest) + '"';
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        return new Node(id, r.getString("kind"), r.getString("name"),
                r.getTimestamp("modified_at").toInstant(), bytes, revision, tag);
    }
}
