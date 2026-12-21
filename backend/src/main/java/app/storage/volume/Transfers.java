package app.storage.volume;

import app.storage.access.Failure;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class Transfers {
    private final Map<UUID,Integer> active = new HashMap<>();
    private final Map<UUID,Integer> readers = new HashMap<>();
    private final Set<UUID> removing = new HashSet<>();
    private long reserved;
    private int count;
    @Value("${storage.transfers}") int total;
    @Value("${storage.per-owner}") int personal;
    @Value("${storage.staging}") long staging;
    @Value("${storage.reserve}") long reserve;

    public interface Slot extends AutoCloseable { void close(); }

    public Slot acquire(UUID space, long bytes, ObjectsVolume volume) {
        long free;
        try {
            free = bytes >= 0 ? volume.free() : 0;
        } catch (IOException e) {
            throw Failure.unavailable();
        }
        return book(space, bytes, free);
    }

    private synchronized Slot book(UUID space, long bytes, long free) {
        if (count >= total || active.getOrDefault(space, 0) >= personal) throw new Failure(429, "BUSY");
        if (bytes >= 0 && (bytes > staging - reserved || bytes > free - reserve - reserved))
            throw new Failure(503, "DISK_LIMIT");
        long budget = Math.max(bytes, 0);
        active.merge(space, 1, Integer::sum);
        count++;
        reserved += budget;
        return () -> {
            synchronized (this) {
                decrement(active, space);
                count--;
                reserved -= budget;
            }
        };
    }

    private static void decrement(Map<UUID,Integer> counts, UUID key) {
        counts.compute(key, (_, n) -> n == 1 ? null : n - 1);
    }

    public synchronized Slot pin(UUID key) {
        if (removing.contains(key)) return null;
        readers.merge(key, 1, Integer::sum);
        return () -> {
            synchronized (this) { decrement(readers, key); }
        };
    }

    public synchronized boolean claim(UUID key) {
        return !readers.containsKey(key) && removing.add(key);
    }

    public synchronized void release(UUID key) { removing.remove(key); }
}
