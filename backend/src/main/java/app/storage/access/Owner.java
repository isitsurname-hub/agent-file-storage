package app.storage.access;

import java.time.Instant;
import java.util.UUID;

public record Owner(UUID user, String login, UUID space, Instant since) {}
