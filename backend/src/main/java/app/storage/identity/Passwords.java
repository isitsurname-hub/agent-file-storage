package app.storage.identity;

import app.storage.access.Failure;
import app.storage.access.Owner;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.security.authentication.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public final class Passwords implements AuthenticationManager {
    private final Accounts accounts;
    private final Semaphore slots = new Semaphore(2);
    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 19456, 2);
    private final String dummy = encoder.encode(UUID.randomUUID().toString());

    public Passwords(Accounts accounts) { this.accounts = accounts; }

    public static String validate(String login, String password) {
        if (login == null || !login.matches("[A-Za-z0-9_]{3,48}") || password == null)
            throw Failure.invalid();
        int length = password.codePointCount(0, password.length());
        if (length < 15 || length > 128 || password.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE))
            throw Failure.invalid();
        return login.toLowerCase(Locale.ROOT);
    }

    private <T> T bounded(Supplier<T> operation) {
        if (!slots.tryAcquire()) throw new Failure(429, "BUSY");
        try {
            return operation.get();
        } finally {
            slots.release();
        }
    }

    public String hash(String password) {
        return bounded(() -> encoder.encode(password));
    }

    @Override public Authentication authenticate(Authentication credentials) {
        String login = credentials.getName();
        var account = accounts.find(login);
        boolean matches = bounded(() -> encoder.matches((String) credentials.getCredentials(),
                account.map(Accounts.Account::hash).orElse(dummy)));
        if (!matches || account.isEmpty()) throw new BadCredentialsException("Unauthorized");
        var a = account.get();
        return UsernamePasswordAuthenticationToken.authenticated(
                new Owner(a.user(), login, a.space(), Instant.now()), null, java.util.List.of());
    }
}
