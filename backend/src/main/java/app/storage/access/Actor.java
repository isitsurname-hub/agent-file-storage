package app.storage.access;

import java.util.UUID;

public record Actor(Owner owner, UUID token, UUID root, boolean writable) {
    public UUID space() { return owner.space(); }
    public boolean agent() { return token != null; }
    public static Actor browser(Owner owner) { return new Actor(owner, null, owner.space(), true); }
    public void checkWrite() { if (!writable) throw Failure.forbidden(); }
}
