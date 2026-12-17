package dev.florium.anticheat.services;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import dev.florium.anticheat.services.punishing.impl.ClassicPunish;
import dev.florium.anticheat.services.punishing.impl.RoulettePunish;
import org.bukkit.*;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

public final class AnimatedPunishService {
    public static final List<Supplier<IPunishAnimator>> ANIMATORS = List.of(
            ClassicPunish::new,
            RoulettePunish::new);

    private static final List<PlayerProfile> active = new CopyOnWriteArrayList<>();

    private AnimatedPunishService() {}

    public record Reason(String check, String detail) {}

    public static void punish(PlayerProfile profile, Reason reason) {
        punish(profile, reason, null);
    }

    public static void punish(PlayerProfile profile, Reason reason, @Nullable String name) {
        if (profile.punishAnimator != null) return;
        profile.setPunishmentReason(reason);
        profile.punishAnimator = selectAnimator(name);
        active.add(profile);
        profile.punishAnimator.startAnim(profile);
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

    private static void tick() {
        for (PlayerProfile profile : active) {
            var animator = profile.punishAnimator;
            if (animator == null) continue;
            PlatformScheduler.runEntity(FloriumAC.getInstance(), profile.getPlayer(),
                    () -> advance(profile, animator), () -> finish(profile, animator));
        }
    }

    private static void advance(PlayerProfile profile, IPunishAnimator animator) {
        if (profile.punishAnimator != animator) return;
        if (profile.isOnline()) {
            animator.tickAnim(profile);
            if (animator.animation <= animator.duration()) return;
        }
        finish(profile, animator);
    }

    private static void finish(PlayerProfile profile, IPunishAnimator animator) {
        if (profile.punishAnimator != animator) return;
        try {
            animator.endAnim(profile);
            var reason = profile.getPunishmentReason();
            if (reason == null) return; // Animation-only command.
            var check = profile.getPendingPunishCheck();
            if (check != null) profile.forcePunish(check);
            else profile.forcePunish(reason.check(), reason.detail());
        } finally {
            active.remove(profile);
            profile.punishAnimator = null;
            profile.setPunishAnimation(0);
            profile.setPunishmentReason(null);
        }
    }
}
