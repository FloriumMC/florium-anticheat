package dev.florium.anticheat.checks;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.config.CheckAction;
import dev.florium.anticheat.api.config.ServerReport;
import dev.florium.anticheat.api.discord.DiscordWebhook;
import dev.florium.anticheat.api.events.FloriumFlagEvent;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.platform.PAPIHook;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.AnimatedPunishService;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import lombok.Getter;

import java.util.*;

public abstract class Check {
    @Getter
    protected final PlayerProfile profile;
    protected Map<String, Object> localCfg = new TreeMap<>();
    protected final Map<String, ServerReport.Parameter> settingDetails = new HashMap<>();
    ServerReport.Definition definition;
    public boolean enabled = true;
    public boolean experimental = false;
    public enum Category { COMBAT, MOVEMENT, NETWORK, NEURAL }

    public final Category category;
    public final String name;
    public final String desc;
    public final String label;
    public int vlBuffer = 0;
    public int vlLimit = -1;
    public int decreaseDamage = 0;
    public List<String> actions = List.of("1:1 [alert]");
    private List<CheckAction> compiled = List.of(CheckAction.parse("[alert]"));
    private List<CheckAction> localCommands = List.of();
    private long flags, testFlags;

    public final void setLocalActions(List<String> lines, List<String> allowed) {
        compiled = lines.stream().map(CheckAction::parse).toList();
        if (compiled.stream().allMatch(a -> a.permitted(allowed))) {
            localCommands = List.of();
            actions = List.copyOf(lines);
            return;
        }
        localCommands = compiled.stream().filter(a -> !a.command().isEmpty()).toList();
        // Keep private command templates off the wire. The site can retain or remove the group.
        var visible = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i++) {
            if (compiled.get(i).command().isEmpty()) visible.add(lines.get(i));
            else if (!visible.contains("[local]")) visible.add("[local]");
        }
        actions = List.copyOf(visible);
    }

    final void setActions(List<String> lines, List<String> allowed, boolean restoringLocal) {
        var next = new ArrayList<CheckAction>();
        var accepted = new ArrayList<String>();
        for (String line : lines) {
            var action = CheckAction.parse(line);
            if (action.type().equals("local")) {
                if (localCommands.isEmpty()) continue;
                for (var local : localCommands) {
                    if (restoringLocal || local.safeForWeb()) next.add(local);
                }
            } else {
                if (!action.permitted(allowed)) continue;
                next.add(action);
            }
            accepted.add(line);
        }
        compiled = List.copyOf(next);
        actions = List.copyOf(accepted);
    }

    public final List<String> punishCommands() {
        return compiled.stream().filter(a -> a.type().equals("punish")).map(CheckAction::command).toList();
    }

    protected Check(PlayerProfile profile, String label, Category category, String name, String description) {
        this.profile = profile;
        this.label = label;
        this.category = category;
        this.name = name;
        this.desc = description;
    }

    public final void reloadFrom(Check prototype) {
        if (prototype == null || prototype == this) {
            return;
        }
        this.enabled = prototype.enabled;
        this.experimental = prototype.experimental;
        this.vlLimit = prototype.vlLimit;
        this.decreaseDamage = prototype.decreaseDamage;
        this.actions = prototype.actions;
        this.compiled = prototype.compiled;
        this.localCommands = prototype.localCommands;
        applyConfig(new HashMap<>(prototype.getConfig()));
    }

    public abstract void event(Object event);

    public void applyConfig(Map<String, Object> params) {
        localCfg = params;
    }

    public Map<String, Object> getConfig() {
        return localCfg;
    }

    public void alert(String message, float vl) {
        this.alert(message, vl, false);
    }

    public void alert(String message, float vl, boolean test) {
        if (!CheckEvents.isRemoteEnabled()) return;
        if (!test) Checks.detected(label);
        profile.getCheckFlags().merge(label, 1L, Long::sum);
        this.vlBuffer += 1;
        long count = test ? ++testFlags : ++flags;
        boolean punish = false;
        for (CheckAction action : compiled) {
            if (!action.fires(count)) continue;
            switch (action.type()) {
                case "alert" -> notifyStaff(message, test);
                case "webhook" -> sendWebhook(message);
                case "log" -> FloriumAC.getInstance().getLogger().info(profile.getPlayer().getName()
                        + " " + name + " VL " + vlBuffer + " " + message);
                case "proxy" -> sendProxyAlert(message);
                case "console" -> {
                    if (!test && !ConfigCache.TEST) profile.runCheckCommand(action.command(), this);
                }
                case "punish" -> punish = true;
            }
        }
        if (!test) SuppressionEffects.onFlag(profile, decreaseDamage, this instanceof NeuralCheck, localShuffle(), label);
        profile.run(new FloriumFlagEvent(profile.getPlayer(), this.label, message, vlBuffer, test));
        if (!test && !ConfigCache.TEST && punish) punishIfReady();
    }

    private void notifyStaff(String message, boolean test) {
        String buffer = vlLimit == -1 ? Integer.toString(vlBuffer) : vlBuffer + " / " + vlLimit;
        String text = Translation.get("alert")
                .replace("%buffer%", buffer)
                .replace("%message%", message)
                .replace("%player%", profile.getPlayer().getName())
                .replace("%check%", test ? name + "<dark_gray>*</dark_gray>" : name);
        MessageUtils.sendAsAlert(PAPIHook.set(text, profile.getPlayer()));
    }

    private void sendWebhook(String message) {
        String url = DiscordWebhook.BASE;
        if (url == null || !url.startsWith("https://")) return;
        DiscordWebhook.sendDetection(url, profile.getPlayer().getName(), name, message,
                vlBuffer, (int) profile.transactionPing);
    }

    private void sendProxyAlert(String message) {
        if (!ConfigCache.PROXY_ALERT_ENABLED) return;
        PlatformScheduler.runEntity(FloriumAC.getInstance(), profile.getPlayer(), () -> {
            var proxy = FloriumAC.getProxyAlert();
            if (proxy != null) proxy.alertProxy(profile, name + " " + message);
        });
    }

    private void punishIfReady() {
        if (vlLimit == -1 || vlBuffer < vlLimit || profile.isPunishmentExempt()) return;
        if (ConfigCache.PUNISH_EFFECT) {
            AnimatedPunishService.punish(profile, this);
        } else {
            profile.forcePunish(this);
        }
    }

    protected void sendSilent(PacketWrapper<?> wrapper) {
        PacketEvents.getAPI().getPlayerManager().sendPacketSilently(this.profile.getPlayer(), wrapper);
    }

    protected void debug(Object obj) {
        profile.getPlayer().sendMessage("[debug] " + obj);
    }

    protected boolean localShuffle() {
        return false;
    }
}
