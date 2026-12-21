package app.storage.identity;

import app.storage.access.Failure;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public final class Attempts {
    private record Hit(long when) {}
    private record Window(long duration, Deque<Hit> hits) {
        void expire(long now) {
            while (!hits.isEmpty() && now - hits.peek().when >= duration) hits.remove();
        }
    }

    private final Map<String, Window> windows = new HashMap<>();

    private Deque<Hit> check(String key, int minutes, int limit, long now) {
        if (windows.size() >= 4096) {
            windows.values().removeIf(w -> {
                w.expire(now);
                return w.hits.isEmpty();
            });
            if (windows.size() >= 4096 && !windows.containsKey(key)) throw limited();
        }
        var window = windows.computeIfAbsent(key,
                _ -> new Window(TimeUnit.MINUTES.toNanos(minutes), new ArrayDeque<>()));
        window.expire(now);
        if (window.hits.size() >= limit) throw limited();
        return window.hits;
    }

    private Failure limited() { return new Failure(429, "RATE_LIMIT"); }

    public synchronized void request(String address, UUID user) {
        long now = System.nanoTime();
        check("ip:" + address, 1, 300, now).add(new Hit(now));
        if (user != null) check("user:" + user, 1, 120, now).add(new Hit(now));
    }

    public synchronized void subject(UUID token) {
        long now = System.nanoTime();
        check("token:" + token, 1, 120, now).add(new Hit(now));
    }

    public synchronized void revocation(UUID owner) {
        long now = System.nanoTime();
        check("revoke:" + owner, 1, 20, now).add(new Hit(now));
    }

    public synchronized void registration(String address) {
        long now = System.nanoTime();
        check("registration:" + address, 60, 5, now).add(new Hit(now));
    }

    // Reserve in-flight checks too. Only successful checks return their own slot.
    public synchronized Runnable login(String address, String login) {
        long now = System.nanoTime();
        var ip = check("login-ip:" + address, 5, 20, now);
        var name = check("login:" + login, 5, 5, now);
        Hit hit = new Hit(now);
        ip.add(hit);
        name.add(hit);
        return () -> {
            synchronized (this) {
                ip.remove(hit);
                name.remove(hit);
            }
        };
    }
}
