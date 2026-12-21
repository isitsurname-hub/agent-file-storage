package app.storage.config;

public final class OfflineMode {
    private OfflineMode() {}

    public static void check(boolean restore) {
        app.storage.jdbc.Offline.check(restore);
    }
}
