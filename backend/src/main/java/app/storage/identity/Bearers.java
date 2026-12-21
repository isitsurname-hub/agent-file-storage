package app.storage.identity;

import app.storage.access.*;
import java.security.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public final class Bearers {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final Grants grants;

    public Bearers(Grants grants) { this.grants = grants; }

    public record Key(UUID id, byte[] verifier, String secret) {
        @Override public String toString() { return "Key"; }
    }

    private static byte[] hash(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Key generate() {
        UUID id = UUID.randomUUID();
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return new Key(id, hash(bytes), "afs1." + id + "." + ENCODER.encodeToString(bytes));
    }

    public Actor authenticate(String header) {
        if (header == null || header.length() != 92 || !header.startsWith("Bearer afs1.")
                || header.charAt(48) != '.') throw Failure.unauthorized();
        try {
            String identifier = header.substring(12, 48);
            UUID id = UUID.fromString(identifier);
            String encoded = header.substring(49);
            byte[] raw = Base64.getUrlDecoder().decode(encoded);
            if (id.version() != 4 || id.variant() != 2 || !id.toString().equals(identifier)
                    || !ENCODER.encodeToString(raw).equals(encoded)) throw Failure.unauthorized();
            var credential = grants.find(id);
            if (!MessageDigest.isEqual(hash(raw), credential == null ? new byte[32] : credential.verifier())
                    || credential == null) throw Failure.unauthorized();
            return credential.actor();
        } catch (IllegalArgumentException e) {
            throw Failure.unauthorized();
        }
    }
}
