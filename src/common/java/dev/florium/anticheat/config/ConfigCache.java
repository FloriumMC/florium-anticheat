package dev.florium.anticheat.config;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.discord.DiscordWebhook;

import java.util.List;

public final class ConfigCache {

    private ConfigCache() {}

    public static double VL_LIMIT;
    public static float VL_RESET;
    public static String ALERT_MSG;
    public static String BAN_COMMAND;
    public static String BC_MSG;
    public static String HIGHLIGHT;
    public static String SERVER_NAME;
    public static String PROXY_ALERT;
    public static boolean PUNISH_EFFECT;
    public static boolean INTERACT_SPELL;
    public static boolean SMALL_CAPS;
    public static boolean PROXY_ALERT_ENABLED;
    public static String DISCORD_URL;
    public static boolean TEST;
    public static boolean SOS_ENABLED;
    public static boolean SOS_COMMAND;
    public static List<String> SOS_TRIGGERS;

    // Cached packet-flow settings: read from Netty threads on every outgoing packet.
    public static volatile int PACKET_FLOW_HEALTH_TYPE = -1;
    public static volatile float PACKET_FLOW_HEALTH_VALUE = 20.0F;
    public static volatile int PACKET_FLOW_DROPPED_ITEM_TYPE = -1;
    public static volatile int PACKET_FLOW_INVENTORY_TYPE = -1;
    public static volatile int PACKET_FLOW_TAB_COMPLETE_TYPE = -1;
    public static volatile boolean PACKET_FLOW_TAB_COMPLETE_HIDE_FLORIUM = true;
    public static volatile List<String> PACKET_FLOW_TAB_COMPLETE_LIST = List.of();

    public static void loadConfig() {
        var config = FloriumAC.getInstance().getConfig();
        VL_LIMIT = config.getDouble("vlLimit", 100);
        VL_RESET = (float) config.getDouble("vlReset", 15);
        HIGHLIGHT = config.getString("highlight", "<gradient:light_purple:dark_purple>");
        ALERT_MSG = config.getString("alertMsg", "%prefix%</gradient> <gray>- <white>%player%&7 провалил <white>%check%&7 (<white>%component%&7) %info% [%vl%/%vlLimit%]");
        BAN_COMMAND = config.getString("banCommand", "ban %player% 1d %prefix%");
        BC_MSG = config.getString("bcMsg", "%prefix%</gradient> &7- %message%");
        PUNISH_EFFECT = config.getBoolean("punishEffect", false);
        INTERACT_SPELL = config.getBoolean("interactSpell", false);

        SERVER_NAME = config.getString("proxy.server-name", "rename-it");
        PROXY_ALERT = config.getString("proxy.proxy-alert", "%prefix% &8[%server%] &7- <white>%player% &7подозревается в использовании читов &8[%info%]");
        PROXY_ALERT_ENABLED = config.getBoolean("proxy.enabled", true);

        DISCORD_URL = config.getString("discord.url");
        TEST = config.getBoolean("test", false);
        SOS_ENABLED = config.getBoolean("sos.enabled", false);
        SOS_COMMAND = config.getBoolean("sos.enable_command", false);
        SOS_TRIGGERS = config.getStringList("sos.trigger_messages");
        DiscordWebhook.BASE = DISCORD_URL;

        SMALL_CAPS = config.getBoolean("smallcaps", false);

        PACKET_FLOW_HEALTH_TYPE = config.getInt("packet-flow.health.type", -1);
        PACKET_FLOW_HEALTH_VALUE = (float) config.getDouble("packet-flow.health.value", 20.0);
        PACKET_FLOW_DROPPED_ITEM_TYPE = config.getInt("packet-flow.dropped-item.type", -1);
        PACKET_FLOW_INVENTORY_TYPE = config.getInt("packet-flow.inventory.type", -1);
        PACKET_FLOW_TAB_COMPLETE_TYPE = config.getInt("packet-flow.tab-complete.type", -1);
        PACKET_FLOW_TAB_COMPLETE_HIDE_FLORIUM = config.getBoolean("packet-flow.tab-complete.hide-florium", true);
        PACKET_FLOW_TAB_COMPLETE_LIST = List.copyOf(config.getStringList("packet-flow.tab-complete.list"));
    }
}
