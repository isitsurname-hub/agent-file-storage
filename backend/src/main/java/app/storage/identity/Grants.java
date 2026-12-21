package app.storage.identity;

import app.storage.access.Actor;
import java.time.Instant;
import java.util.*;

public interface Grants {
    record Token(UUID id, UUID rootId, String label, String mode, Instant issuedAt, Instant expiresAt, String state) {}
    record Credential(Actor actor, byte[] verifier) {}
    Credential find(UUID id);
    long generation(UUID space);
    boolean valid(Actor actor, long generation, boolean write);
    int active(UUID space);
    Token issue(UUID space, UUID id, UUID root, String label, String mode, byte[] digest, int ttl);
    List<Token> tokens(UUID space, Instant time, UUID id, int limit);
    boolean closed(UUID space, UUID id);
    boolean revoke(UUID space, UUID id);
    void expire(UUID space);
    void detach(UUID space, UUID folder);
}
