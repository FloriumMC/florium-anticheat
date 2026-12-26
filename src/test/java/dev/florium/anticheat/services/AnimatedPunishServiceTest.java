package dev.florium.anticheat.services;

import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AnimatedPunishServiceTest {
    private static Player player() {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLocation" -> new Location(null, 0, 0, 0);
                    case "isOnline" -> true;
                    default -> throw new AssertionError(method.getName());
                });
    }

    private static final class Animation extends IPunishAnimator {
        int starts, ends, releases;
        public String name() { return "test"; }
        public void startAnim(PlayerProfile profile) { starts++; }
        public void tickAnim(PlayerProfile profile) { animation++; }
        public void endAnim(PlayerProfile profile) { ends++; }
        public void releaseItems() { releases++; }
    }

    @AfterEach void clear() { AnimatedPunishService.shutdown(); }

    @Test void exitAndStaleTicksFinishExactlyOnce() {
        var player = player();
        var profile = new PlayerProfile(player);
        var calls = new AtomicInteger();
        var animation = new Animation();
        var session = new AnimatedPunishService.Session(player, animation, calls::incrementAndGet);
        assertTrue(AnimatedPunishService.start(profile, session));
        AnimatedPunishService.advance(profile, session);
        assertEquals(1, animation.starts);
        assertEquals(0, calls.get());
        assertFalse(AnimatedPunishService.start(profile, new AnimatedPunishService.Session(player, animation, null)));
        AnimatedPunishService.onQuit(profile, player);
        AnimatedPunishService.onQuit(profile, player);
        AnimatedPunishService.advance(profile, session);
        assertEquals(1, animation.ends);
        assertEquals(1, calls.get());
    }

    @Test void oldAnimationCannotAccessReplacementInventory() {
        var player = player();
        var profile = new PlayerProfile(player);
        var calls = new AtomicInteger();
        var animation = new Animation();
        var session = new AnimatedPunishService.Session(player, animation, calls::incrementAndGet);
        AnimatedPunishService.start(profile, session);
        AnimatedPunishService.advance(profile, session);
        profile.setPlayer(player());
        AnimatedPunishService.advance(profile, session);
        assertEquals(0, animation.ends);
        assertEquals(1, animation.releases);
        assertEquals(1, calls.get());
    }

    @Test void offlineProfileSkipsAnimationAndExpandsConsoleCommand() {
        var player = player();
        var profile = new PlayerProfile(player);
        profile.setOnline(false);
        var calls = new AtomicInteger();
        var animation = new Animation();
        var session = new AnimatedPunishService.Session(player, animation, calls::incrementAndGet);
        assertTrue(AnimatedPunishService.start(profile, session));
        AnimatedPunishService.advance(profile, session);
        assertEquals(0, animation.starts);
        assertEquals(1, calls.get());
        assertEquals("ban Example Manual 0.0/100.0 by Staff", AnimatedPunishService.expandCommand(
                " /ban %player% %check% %vl%/%vlLimit% %info%", "Example",
                new AnimatedPunishService.Reason("Manual", "by Staff"), 0, 100));
    }

    @Test void animationOnlyCanFinishWithoutPunishment() {
        var player = player();
        var profile = new PlayerProfile(player);
        var animation = new Animation();
        var session = new AnimatedPunishService.Session(player, animation, null);
        AnimatedPunishService.start(profile, session);
        AnimatedPunishService.advance(profile, session);
        AnimatedPunishService.onQuit(profile, player);
        assertEquals(1, animation.ends);
    }
}
