package app.storage.identity;

import java.util.Optional;
import java.util.UUID;

public interface Accounts {
    record Account(UUID user, UUID space, String hash) {
        @Override public String toString() { return "Account"; }
    }
    Optional<Account> find(String login);
    void create(UUID id, String login, String hash, UUID space, long quota);
}
