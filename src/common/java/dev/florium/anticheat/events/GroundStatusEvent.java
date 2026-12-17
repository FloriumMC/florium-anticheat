package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Location;

/**
 * Carries both the untrusted client ground bit and the ground contact resolved
 * from loaded server collision shapes.
 */
public final class GroundStatusEvent {

    private final PlayerProfile profile;
    private final Location from;
    private final Location to;
    private final boolean claimedOnGround;
    private final boolean verifiedOnGround;
    private final boolean verificationKnown;
    private final boolean positionChanged;

    public GroundStatusEvent(
            PlayerProfile profile,
            Location from,
            Location to,
            boolean claimedOnGround,
            boolean verifiedOnGround,
            boolean verificationKnown,
            boolean positionChanged
    ) {
        this.profile = profile;
        this.from = from == null ? null : from.clone();
        this.to = to == null ? null : to.clone();
        this.claimedOnGround = claimedOnGround;
        this.verifiedOnGround = verifiedOnGround;
        this.verificationKnown = verificationKnown;
        this.positionChanged = positionChanged;
    }

    public PlayerProfile getProfile() {
        return profile;
    }

    public Location getFrom() {
        return from == null ? null : from.clone();
    }

    public Location getTo() {
        return to == null ? null : to.clone();
    }

    public boolean isClaimedOnGround() {
        return claimedOnGround;
    }

    public boolean isVerifiedOnGround() {
        return verifiedOnGround;
    }

    public boolean isVerificationKnown() {
        return verificationKnown;
    }

    public boolean isPositionChanged() {
        return positionChanged;
    }
}
