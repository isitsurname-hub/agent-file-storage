package app.storage.catalog;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface Catalog {
    record Workspace(UUID rootId, String usedBytes, String quotaBytes) {}
    record Node(UUID id, String kind, String name, Instant modifiedAt, String bytes, String revision, String etag) {}
    record Metadata(Node node, String path) {}
    record Page(List<Node> items, String next) {}
    record Target(Metadata metadata, int depth) {}

    Workspace lock(UUID space, UUID user, boolean write);
    Target target(UUID space, UUID id, int maxDepth, UUID anchor);
    List<Node> children(UUID space, UUID folder, String after, int limit);
    UUID volumeId();
    boolean unlinked(UUID space, UUID key);
    void checkUsage(UUID space);
    int count(UUID space);
    void insert(UUID space, UUID id, UUID parent, String name);
    record Effect(UUID token, String mode, String direction) {}
    UUID parent(UUID space, UUID id);
    int height(UUID space, UUID source, int depth);
    List<Effect> effects(UUID space, UUID source, UUID old, UUID dest, int depth);
    void move(UUID space, UUID source, UUID old, UUID dest);
    void rename(UUID space, UUID id, String name);
}
