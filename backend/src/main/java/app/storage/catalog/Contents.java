package app.storage.catalog;

import java.util.UUID;

public interface Contents {
    record Version(UUID key, long revision, long size, byte[] digest) {}
    Version current(UUID space, UUID id);
    boolean taken(UUID space, UUID parent, String name);
    void publish(UUID space, UUID id, UUID parent, String name, UUID key, long size, byte[] hash, Version old);
    void delete(UUID space, UUID id, Version old);
}
