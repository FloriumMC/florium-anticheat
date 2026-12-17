package dev.florium.anticheat.services.punishing;

import dev.florium.anticheat.player.PlayerProfile;

public abstract class IPunishAnimator {
    public float animation;
    public abstract void startAnim(PlayerProfile profile);
    public abstract void tickAnim(PlayerProfile profile);
    public abstract void endAnim(PlayerProfile profile);
    /** Stop effects without applying the destructive completion action. */
    public void cancelAnim(PlayerProfile profile) {
    }
    public int duration() {
        return 100;
    }
    abstract public String name();
}
