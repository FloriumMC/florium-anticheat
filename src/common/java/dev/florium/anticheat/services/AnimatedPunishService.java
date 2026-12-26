package dev.florium.anticheat.services;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import dev.florium.anticheat.services.punishing.impl.ClassicPunish;
import dev.florium.anticheat.services.punishing.impl.RoulettePunish;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

public final class AnimatedPunishService {
    public static final List<Supplier<IPunishAnimator>> ANIMATORS = List.of(
            ClassicPunish::new,
            RoulettePunish::new);

    private static final ConcurrentHashMap<PlayerProfile, Session> active = new ConcurrentHashMap<>();

    private AnimatedPunishService() {}

    public record Reason(String check, String detail) {}

    static final class Session {
        final Player player;
        final IPunishAnimator animator;
        final Runnable punishment;
        boolean started;

        Session(Player player, IPunishAnimator animator, Runnable punishment) {
            this.player = player;
            this.animator = animator;
            this.punishment = punishment;
        }
    }

    public static void punish(PlayerProfile profile, Reason reason) {
        punish(profile, reason, null);
    }

    public static void punish(PlayerProfile profile, Check check) {
        start(profile, null, () -> profile.forcePunish(check));
    }

    public static boolean punish(PlayerProfile profile, Reason reason, @Nullable String name) {
        String target = profile.getPlayer().getName();
        return start(profile, name, reason == null ? null : () -> {
            if (!profile.isPunishmentExempt()) punishByName(target, reason, profile);
        });
    }

    private static boolean start(PlayerProfile profile, String animation, Runnable punishment) {
        var session = new Session(profile.getPlayer(), selectAnimator(animation), punishment);
        return start(profile, session);
    }

    static boolean start(PlayerProfile profile, Session session) {
        if (active.putIfAbsent(profile, session) != null) return false;
        if (!profile.isOnline()) finish(profile, session, false);
        return true;
    }

    static String expandCommand(String template, String target, Reason reason, float vl, double limit) {
        return template.strip().replaceFirst("^/+", "").stripLeading()
                .replace("%player%", target).replace("%check%", reason.check())
                .replace("%info%", reason.detail()).replace("%vl%", String.valueOf(vl))
                .replace("%vlLimit%", String.valueOf(limit));
    }

    public static void punishByName(String target, Reason reason, @Nullable PlayerProfile profile) {
        String command = expandCommand(ConfigCache.BAN_COMMAND, target, reason,
                profile == null ? 0 : profile.getVl(), ConfigCache.VL_LIMIT);
        if (command.isBlank()) return;
        PlatformScheduler.runGlobal(FloriumAC.getInstance(), () -> {
            Player current = Bukkit.getPlayerExact(target);
            if (current != null && current.hasPermission("florium.admin")) return;
            if (Bukkit.getOperators().stream().anyMatch(op -> target.equalsIgnoreCase(op.getName()))) return;
            if (profile != null) {
                profile.setIgnoreExitBan(true);
                profile.setVl(0);
            }
            if (Bukkit.dispatchCommand(Bukkit.getConsoleSender(), MessageUtils.translateLegacyColors(command))) {
                FloriumAC.bannedPerMinuteCount.incrementAndGet();
            } else {
                FloriumAC.getInstance().getLogger().warning("banCommand was not handled for " + target);
            }
        });
    }

    private static IPunishAnimator selectAnimator(String name) {
        if (name != null) {
            for (var factory : ANIMATORS) {
                var animator = factory.get();
                if (animator.name().equalsIgnoreCase(name)) return animator;
            }
        }
        return ANIMATORS.get(ThreadLocalRandom.current().nextInt(ANIMATORS.size())).get();
    }

    public static void init() {
        PlatformScheduler.repeatGlobal(FloriumAC.getInstance(), AnimatedPunishService::tick, 1L, 1L);
    }

    public static void shutdown() {
        active.clear();
    }

    public static void onQuit(PlayerProfile profile, Player player) {
        var session = active.get(profile);
        if (session != null && session.player == player) finish(profile, session, true);
    }

    private static void tick() {
        active.forEach((profile, session) -> {
            Runnable retired = () -> finish(profile, session, false);
            try {
                if (!profile.isOnline() || profile.getPlayer() != session.player
                        || !PlatformScheduler.runEntity(FloriumAC.getInstance(), session.player,
                        () -> advance(profile, session), retired)) retired.run();
            } catch (RuntimeException failure) {
                retired.run();
                FloriumAC.getInstance().getLogger().log(Level.WARNING, "Could not schedule punishment animation", failure);
            }
        });
    }

    static void advance(PlayerProfile profile, Session session) {
        if (active.get(profile) != session) return;
        if (!profile.isOnline() || profile.getPlayer() != session.player || !session.player.isOnline()) {
            finish(profile, session, false);
            return;
        }
        try {
            if (!session.started) {
                session.started = true;
                session.animator.startAnim(profile);
            }
            session.animator.tickAnim(profile);
            if (session.animator.animation <= session.animator.duration()) return;
        } catch (RuntimeException failure) {
            FloriumAC.getInstance().getLogger().log(Level.WARNING, "Punishment animation interrupted", failure);
        }
        finish(profile, session, true);
    }

    private static void finish(PlayerProfile profile, Session session, boolean owned) {
        // Quit, an already queued tick and a retired scheduler may all reach this point.
        if (!active.remove(profile, session)) return;
        try {
            if (session.started) {
                if (owned && profile.getPlayer() == session.player) session.animator.endAnim(profile);
                else session.animator.releaseItems();
            }
        } catch (RuntimeException failure) {
            FloriumAC.getInstance().getLogger().log(Level.WARNING, "Could not finish punishment effects", failure);
        } finally {
            if (session.punishment != null) session.punishment.run();
        }
    }
}
