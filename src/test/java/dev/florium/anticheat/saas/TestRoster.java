package dev.florium.anticheat.saas;

import dev.florium.anticheat.events.CheckEvents;
import java.util.Set;

public final class TestRoster {
    private final RosterSync session = new RosterSync();

    public TestRoster() {
        CheckEvents.bindLicense(session);
        confirm();
    }

    public void confirm() {
        session.acknowledged(Set.of(), true, false, System.nanoTime());
    }

    public void revoke() { session.invalidate(); }
}
