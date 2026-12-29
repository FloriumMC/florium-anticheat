package dev.florium.anticheat.platform;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.saas.TestRoster;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class TicksTest {
    private static Player online(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline", "isValid" -> true;
                    case "getName" -> "test" + id.toString().substring(0, 5);
                    case "getLocation" -> new Location(null, 0, 64, 0);
                    case "getGameMode" -> GameMode.SURVIVAL;
                    case "getWorld" -> null;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> throw new AssertionError(method.getName());
                });
    }

    private static final class Counter extends Check {
        int calls;
        long last;
        Counter(PlayerProfile profile) {
            super(profile, "counter", Category.NETWORK, "Counter", "Test only");
            profile.getChecks().add(this);
        }
        @Override public void event(Object event) {
            last = ((ServerTickEvent) event).tick;
            calls++;
        }
    }

    @AfterEach void close() {
        CheckEvents.clear();
    }

    @Test void onlyAnActiveLicenseAndAnEnabledPanelCanDispatchChecks() {
        CheckEvents.clear();
        var profile = new PlayerProfile(online(UUID.randomUUID()));
        var counter = new Counter(profile);
        Runnable run = () -> profile.run(new ServerTickEvent(1));
        run.run();
        assertEquals(0, counter.calls);
        var lease = new TestRoster();
        run.run();
        assertEquals(1, counter.calls);
        CheckEvents.setRemoteEnabled(false);
        run.run();
        assertEquals(1, counter.calls);
        lease.revoke();
        CheckEvents.setRemoteEnabled(true);
        run.run();
        assertEquals(1, counter.calls);
        lease.confirm();
        run.run();
        assertEquals(2, counter.calls);
        CheckEvents.clear();
        run.run();
        assertEquals(2, counter.calls);
    }

    @Test void ownedProfilesRunWithoutQueuedTasksAndOfflineProfilesAreSkipped() {
        new TestRoster();
        List<PlayerProfile> profiles = new ArrayList<>();
        List<Counter> counters = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            var profile = new PlayerProfile(online(UUID.randomUUID()));
            profile.initChecks();
            assertEquals(Checks.getFactories().size(), profile.getChecks().size());
            profiles.add(profile);
            counters.add(new Counter(profile));
        }
        var offline = new PlayerProfile(online(UUID.randomUUID()));
        var retired = new Counter(offline);
        offline.setOnline(false);
        profiles.add(offline);
        int warmup = 100;
        int n = Boolean.parseBoolean(System.getenv("FLORIUM_TICK_BENCH")) ? 2000 : 50;
        long[] times = new long[n];
        for (int i = -warmup; i < n; i++) {
            long start = System.nanoTime();
            Ticks.dispatch(profiles, new ServerTickEvent(i + warmup + 1), p -> true,
                    (p, task) -> fail("Queued a locally owned player"));
            if (i >= 0) times[i] = System.nanoTime() - start;
        }
        assertEquals(0, retired.calls);
        for (var counter : counters) {
            assertEquals(n + warmup, counter.calls);
            assertEquals(n + warmup, counter.last);
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,
                "TICKS profiles=%d checks=%d idleTicks=%d queued=0 p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms%n",
                counters.size(), Checks.getFactories().size(), n, times[n / 2] / 1e6, times[(n * 95 - 1) / 100] / 1e6,
                times[(n * 99 - 1) / 100] / 1e6, times[n - 1] / 1e6);
    }

    @Test void regionTaskNeverRunsAgainstAReconnectedOrRetiredPlayer() {
        new TestRoster();
        var id = UUID.randomUUID();
        var profile = new PlayerProfile(online(id));
        var counter = new Counter(profile);
        Deque<Runnable> tasks = new ArrayDeque<>();
        for (int i = 1; i <= 3; i++) {
            Ticks.dispatch(List.of(profile), new ServerTickEvent(i), p -> false,
                    (player, task) -> tasks.addLast(task));
            assertEquals(0, counter.calls);
            if (i == 1) profile.setPlayer(online(id));
            if (i == 2) profile.setOnline(false);
            tasks.removeFirst().run();
            profile.setOnline(true);
        }
        assertEquals(1, counter.calls);
        assertEquals(3L, counter.last);
    }
}
