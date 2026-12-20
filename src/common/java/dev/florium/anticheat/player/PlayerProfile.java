package dev.florium.anticheat.player;

import com.viaversion.viaversion.api.Via;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.SuppressionState;
import dev.florium.anticheat.compat.viaversion.ViaVersionCompat;
import dev.florium.anticheat.compensated.CWorld;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.neural.NeuralPlayerState;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.rotation.Rotation;
import dev.florium.anticheat.predictionengine.LatencyTracker;
import dev.florium.anticheat.predictionengine.MovementCheckRunner;
import dev.florium.anticheat.predictionengine.MovementInputState;
import dev.florium.anticheat.services.AnimatedPunishService.Reason;
import dev.florium.anticheat.services.AnimatedPunishService;
import dev.florium.anticheat.services.PlayerSyncState;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.utils.MessageUtils;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.*;

@Data
public final class PlayerProfile {

    @Setter
    private Player player;
    private final Set<Check> checks = new HashSet<>();
    private final NeuralPlayerState neural = new NeuralPlayerState();
    private final Map<String, Long> checkFlags = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<Location> pastLoc = new RecentHistory<>(20);
    private final List<Long> ping = new RecentHistory<>(10);
    private final MovementInputState movementInputState = new MovementInputState();
    private final MovementCheckRunner movementCheckRunner = new MovementCheckRunner(this);
    private final LatencyTracker latencyTracker = new LatencyTracker();
    private final PlayerSyncState syncState = new PlayerSyncState();
    private final List<String> logs = new ArrayList<>();
    public volatile boolean transactionSentKeep;
    public volatile boolean transactionBoot = true;
    public volatile long transactionTime, transactionLastTime, transactionPing;
    public volatile short transactionId;
    public volatile int transactionAwaitingId = Integer.MAX_VALUE;
    public int airTicks, flagCount, punishAnimation, teleportTicks;
    public boolean sneaking = false, sprinting = false, ground = false;
    private volatile Location to;
    private volatile Location from;
    private float vl;
    private volatile long attackBlockToTime;
    private long lastTeleport = 0;
    private boolean alerts = true, debug, ignoreExitBan, ignoreFirstTick = true;
    private Reason punishmentReason;
    private Check pendingPunishCheck;
    public final List<Float> probabilities =
            Collections.synchronizedList(new ArrayList<>());
    public Rotation packetRotation = Rotation.ZERO;
    public long tickBase = 0;
    public final SuppressionState suppression = new SuppressionState();
    public volatile float damageCutter = 0;
    public long lastPosition = -1;

    public IPunishAnimator punishAnimator = null;
    public boolean pendingBot = false;
    public int botTicks = -1;

    public long leaveTime = -1;
    private volatile boolean online = true;

    public boolean spectating = false;
    public Player spectateTarget = null;
    public Set<PlayerProfile> spectators = new HashSet<>();
    public Location spectatorLoc = null;
    public GameMode spectatorGM;

    public Entity target = null;

    public String lastKnownVersion = "unknown";

    @Getter
//    private final Society society = new Society(this);
    private final Society society = null; // todo...

    @Getter
    private final CWorld cWorld = new CWorld(this);

    public void processDamageCut() {
        damageCutter = Math.min(damageCutter + 0.5f, 1f);
    }

    public void startSpec(PlayerProfile spectateTarget) {
        if (spectating) stopSpec();
        this.spectateTarget = spectateTarget.getPlayer();
        this.spectatorGM = player.getGameMode();
        this.spectatorLoc = player.getLocation();
        this.spectating = true;
        spectateTarget.spectators.add(this);
        player.teleport(spectateTarget.getPlayer());
        player.setGameMode(GameMode.SPECTATOR);
    }
    public void stopSpec() {
        if (spectateTarget != null) {
            PlayerProfile profile = Players.find(spectateTarget.getUniqueId());
            if (profile != null) {
                profile.spectators.remove(this);
            }
        }
        spectating = false;
        spectateTarget = null;
        player.teleport(spectatorLoc);
        player.setGameMode(spectatorGM);
        spectatorLoc = null;
        spectatorGM = null;
    }

    public PlayerProfile(Player player) {
        this.player = player;
        this.to = this.from = player.getLocation();
        if (ViaVersionCompat.installed) {
            lastKnownVersion = Via.getAPI().getPlayerProtocolVersion(player.getUniqueId()).getName();
        }
    }
    public void instantPunish(String check, String info) {
        AnimatedPunishService.punish(this, new Reason(check, info));
    }

    public void fade(float vl) {
        this.vl -= vl;
        if (this.vl < 0) this.vl = 0;
    }

    public void initChecks() {
        for (var factory : Checks.getFactories()) {
            Check check = factory.apply(this);
            check.reloadFrom(Checks.getInstances().get(check.getClass()));
            checks.add(check);
        }
    }

    public void run(Object handler) {
        if (this.society != null) this.society.event(handler);
        CheckEvents.dispatch(handler, checks);
    }

    @lombok.Getter
    private final dev.florium.anticheat.listeners.UseEntityCancellation useEntityCancellation =
            new dev.florium.anticheat.listeners.UseEntityCancellation();

    public void reloadChecks() {
        reloadChecks(null);
    }

    public void reloadChecks(Class<? extends Check> type) {
        if (!PlatformScheduler.isOwned(player)) {
            PlatformScheduler.runEntity(
                    FloriumAC.getInstance(), player, () -> reloadChecks(type));
            return;
        }
        for (Check check : checks) {
            if (type != null && !type.equals(check.getClass())) continue;
            Check prototype = Checks.getInstances().get(check.getClass());
            check.reloadFrom(prototype);
        }
    }

    private String wrapString(String v) {
        return v.replace("%player%", this.getPlayer().getName())
                .replace("%vl%", String.valueOf(this.vl))
                .replace("%vlLimit%", String.valueOf(ConfigCache.VL_LIMIT)
        );
    }

    public boolean toggleAlerts() {
        this.alerts = !this.alerts;
        return this.alerts;
    }

    public boolean toggleDebug() {
        this.debug = !this.debug;
        return this.debug;
    }

    public boolean isPunishmentExempt() {
        return player.hasPermission("florium.admin");
    }

    public void forcePunish(String check, String info) {
        PlatformScheduler.runGlobal(FloriumAC.getInstance(), () -> {
            FloriumAC.bannedPerMinuteCount.incrementAndGet();
            this.ignoreExitBan = true;
            this.vl = 0;
            String banMsg = this.wrapString(ConfigCache.BAN_COMMAND
                    .replace("%check%", check)
                    .replace("%info%", info));
            if (!banMsg.isEmpty() && !isPunishmentExempt()) {
                Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        MessageUtils.translateLegacyColors(banMsg)
                );
            }
            this.setPunishmentReason(null);
            this.setPendingPunishCheck(null);
        });
    }
    public void runCheckCommand(String command, Check check) {
        String expanded = expandCheckCommand(command, check);
        PlatformScheduler.runGlobal(FloriumAC.getInstance(), () -> {
            if (!ConfigCache.TEST && !isPunishmentExempt() && CheckEvents.isRemoteEnabled())
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), MessageUtils.translateLegacyColors(expanded));
        });
    }

    private String expandCheckCommand(String command, Check check) {
        return command.replace("%check%", check.name).replace("%check_name%", check.name)
                .replace("%description%", check.desc).replace("%info%", check.desc)
                .replace("%vl%", String.valueOf(check.vlBuffer)).replace("%vlLimit%", String.valueOf(check.vlLimit))
                .replace("%player%", player.getName());
    }

    public void forcePunish(Check check) {
        if (isPunishmentExempt()) return;
        PlatformScheduler.runGlobal(FloriumAC.getInstance(), () -> {
            if (isPunishmentExempt()) {
                setPunishmentReason(null);
                setPendingPunishCheck(null);
                return;
            }
            FloriumAC.bannedPerMinuteCount.incrementAndGet();
            this.ignoreExitBan = true;
            this.vl = 0;
            for (String command : check.punishCommands()) {
                if (command != null && !command.isBlank()) {
                    String expanded = expandCheckCommand(command, check);
                    while (expanded.startsWith("/")) {
                        expanded = expanded.substring(1);
                    }
                    if (expanded.isBlank()) {
                        continue;
                    }
                    boolean executed = Bukkit.dispatchCommand(
                            Bukkit.getConsoleSender(),
                            MessageUtils.translateLegacyColors(expanded)
                    );
                    if (!executed) {
                        FloriumAC.getInstance().getLogger().warning(
                                "Command from checks.yml was not handled: "
                                        + expanded);
                    }
                }
            }
            this.setPunishmentReason(null);
            this.setPendingPunishCheck(null);
        });
    }

    public void debug(String msg) {
        if (!debug) {
            return;
        }
        if (!PlatformScheduler.isOwned(player)) {
            PlatformScheduler.runEntity(
                    FloriumAC.getInstance(), player, () -> debug(msg));
            return;
        }
        if (debug)
            this.player.sendMessage(MessageUtils.wrapColors(
                    wrapString("<white>Debug &7- " + msg)
            ));
    }

    public int getEntityId() {
        return this.getPlayer().getEntityId();
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
    @Override
    public boolean equals(Object o) {
        return this == o;
    }
}
