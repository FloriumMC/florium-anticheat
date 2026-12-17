package dev.florium.anticheat.utils;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.impl.AlertCommand;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.config.Translation;
import dev.florium.anticheat.text.MessageRenderer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MessageUtils {

    private static final Pattern PERCENT_PLACEHOLDER =
            Pattern.compile("%[a-zA-Z_][a-zA-Z0-9_.:=-]*%");

    private static final Pattern HEX_PATTERN =
            Pattern.compile("(?i)&#([A-F0-9]{6})");
    private static final Pattern LEGACY_HEX_PATTERN =
            Pattern.compile("(?i)&x(?:&[A-F0-9]){6}");
    private static final Pattern LEGACY_PATTERN =
            Pattern.compile("(?i)&([0-9A-FK-OR])");
    private static final Pattern STYLE_BOUNDARY =
            Pattern.compile("(?i)<(?!/?(?:gradient|rainbow)(?:[:>]))[^>]+>|&(?:#[A-F0-9]{6}|[0-9A-FK-OR])");

    static Map<Character, Character> smallcaps = new HashMap<>();
    static {
        String b = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀѕᴛᴜᴠᴡxʏᴢᴀҕвгдᴇᴇжɜийᴋлмнопᴘстуфхцчшщъыьэюя";
        String a = "abcdefghijklmnopqrstuvwxyzабвгдеёжзийклмнопрстуфхцчшщъыьэюя";
        for (int i = 0; i < a.length(); i++) {
            smallcaps.put(a.charAt(i), b.charAt(i));
        }
    }

    public static String toSmall(String text) {
        StringBuilder out = new StringBuilder(text.length());

        boolean inTag = false;
        boolean inPlaceholder = false;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            // MiniMessage tag: <...>
            if (c == '<') {
                inTag = true;
                out.append(c);
                continue;
            }

            if (c == '>') {
                inTag = false;
                out.append(c);
                continue;
            }

            // Tag attributes (including hover text) must not change placeholder state.
            if (inTag) {
                out.append(c);
                continue;
            }

            // Minecraft colors: &a, &l, &n, etc.
            if (c == '&' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);

                // Hex color: &#RRGGBB
                if (next == '#' && i + 7 < text.length()) {
                    boolean validHex = true;

                    for (int j = 2; j <= 7; j++) {
                        if (Character.digit(text.charAt(i + j), 16) == -1) {
                            validHex = false;
                            break;
                        }
                    }

                    if (validHex) {
                        out.append(text, i, i + 8);
                        i += 7;
                        continue;
                    }
                }

                // Normal Minecraft color: &a, &l, &n, etc.
                out.append(c);
                out.append(next);
                i++;
                continue;
            }

            // Placeholder: {...}
            if (c == '{') {
                inPlaceholder = true;
                out.append(c);
                continue;
            }

            if (c == '}') {
                inPlaceholder = false;
                out.append(c);
                continue;
            }

            // PlaceholderAPI: %...%
            if (c == '%') {
                Matcher placeholder = PERCENT_PLACEHOLDER.matcher(text).region(i, text.length());
                if (placeholder.lookingAt()) {
                    out.append(placeholder.group());
                    i = placeholder.end() - 1;
                    continue;
                }
                out.append(c);
                continue;
            }

            // Не преобразуем содержимое тегов и placeholder'ов
            if (inTag || inPlaceholder) {
                out.append(c);
                continue;
            }

            out.append(
                    smallcaps.getOrDefault(
                            Character.toLowerCase(c),
                            c
                    )
            );
        }

        return out.toString();
    }

    public static void sendMessagesToPlayers(String permission, String message) {
        Component rendered = wrapColors(message);
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> {
                PlayerProfile profile = Players.getProfile(player);
                if (profile != null && profile.isAlerts()
                        && player.hasPermission(permission)) {
                    player.sendMessage(rendered);
                }
            });
        }
    }

    public static void sendMessagesToPlayersNative(String permission, String permission2, String message, boolean alertOnly) {
        Component rendered = wrapColors(message);
        if (AlertCommand.consoleEnabled) {
            MessageUtils.log(rendered);
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> {
                if (player.hasPermission(permission)
                        || player.hasPermission(permission2)) {
                    if (Players.getProfile(player) instanceof PlayerProfile profile) {
                        if (profile.isAlerts() || !alertOnly) {
                            player.sendMessage(rendered);
                        }
                    }
                }
            });
        }
    }
    public static void sendPlayer(Player player, String message) {
        Component rendered = wrapColors(message);
        PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> {
            player.sendMessage(rendered);
        });
    }
    public static void sendMessagesToStaff(String message) {
        sendMessagesToPlayersNative(FloriumAC.permissionStaff,
                FloriumAC.permission, message, false);
    }
    public static void sendMessagesToAdmins(String message) {
        sendMessagesToPlayersNative(FloriumAC.permission,
                FloriumAC.permission, message, false);
    }
    public static void sendAsAlert(String message) {
        sendMessagesToPlayersNative(FloriumAC.permissionStaff,
                FloriumAC.permission, message, true);
    }

    public static Component wrapColors(String input) {
        if (input == null) return null;
        input = input.replace("%prefix%", Translation.get("prefix", "<gradient:#8EF56A:#37D67A:#00C2A8>FAC &7-"));

        if (ConfigCache.SMALL_CAPS) input = toSmall(input);

        return GsonComponentSerializer.gson().deserialize(MessageRenderer.renderJson(toMiniMessage(input)));
    }

    public static Component wrapColors(String... v) {
        Component builder = Component.empty();
        boolean first = true;
        for (String value : v) {
            Component wrapped = wrapColors(value);
            if (!first) {
                builder = builder.append(Component.newline());
            }
            builder = builder.append(wrapped);
            first = false;
        }
        return builder;
    }

    public static String translateLegacyColors(String input) {
        return input == null
                ? null
                : ChatColor.translateAlternateColorCodes('&', input);
    }

    private static String toMiniMessage(String input) {
        Matcher legacyHex = LEGACY_HEX_PATTERN.matcher(input);
        StringBuffer hexBuffer = new StringBuffer();
        while (legacyHex.find()) {
            String sequence = legacyHex.group();
            StringBuilder hex = new StringBuilder(6);
            for (int index = 3; index < sequence.length(); index += 2) {
                hex.append(sequence.charAt(index));
            }
            legacyHex.appendReplacement(
                    hexBuffer,
                    Matcher.quoteReplacement("<reset><#" + hex + ">")
            );
        }
        legacyHex.appendTail(hexBuffer);

        Matcher compactHex = HEX_PATTERN.matcher(hexBuffer.toString());
        String withHex = compactHex.replaceAll(
                match -> "<reset><#" + match.group(1) + ">"
        );
        Matcher legacy = LEGACY_PATTERN.matcher(withHex);
        StringBuffer result = new StringBuffer();
        while (legacy.find()) {
            legacy.appendReplacement(
                    result,
                    Matcher.quoteReplacement(
                            legacyTag(
                                    Character.toLowerCase(
                                            legacy.group(1).charAt(0)
                                    )
                            )
                    )
            );
        }
        legacy.appendTail(result);
        return result.toString();
    }

    private static String legacyTag(char code) {
        return switch (code) {
            case '0' -> "<reset><black>";
            case '1' -> "<reset><dark_blue>";
            case '2' -> "<reset><dark_green>";
            case '3' -> "<reset><dark_aqua>";
            case '4' -> "<reset><dark_red>";
            case '5' -> "<reset><dark_purple>";
            case '6' -> "<reset><gold>";
            case '7' -> "<reset><gray>";
            case '8' -> "<reset><dark_gray>";
            case '9' -> "<reset><blue>";
            case 'a' -> "<reset><green>";
            case 'b' -> "<reset><aqua>";
            case 'c' -> "<reset><red>";
            case 'd' -> "<reset><light_purple>";
            case 'e' -> "<reset><yellow>";
            case 'f' -> "<reset><white>";
            case 'k' -> "<obfuscated>";
            case 'l' -> "<bold>";
            case 'm' -> "<strikethrough>";
            case 'n' -> "<underlined>";
            case 'o' -> "<italic>";
            case 'r' -> "<reset>";
            default -> "";
        };
    }

    public static String getDate() {
        Date date = new Date();
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss dd:MM:yyyy");
        return sdf.format(date);
    }

    public static void log(String msg, TextColor color) {
        Bukkit.getConsoleSender().sendMessage(Component.text(msg).color(color));
    }
    public static void log(Component msg) {
        Bukkit.getConsoleSender().sendMessage(msg);
    }

    static int[][] colors = {
            {85, 255, 100},   // green
            {190, 255, 75},   // lime
            {255, 235, 75},   // yellow
            {255, 155, 55},   // orange
            {158, 0, 12}     // red
    };

    public static TextColor probabilityColor(double probability) {
        double amount = Double.isNaN(probability)
                ? 0.0
                : Math.max(0.0, Math.min(1.0, probability));

        double position = amount * (colors.length - 1);
        int index = Math.min((int) position, colors.length - 2);
        double t = position - index;

        int r = (int) Math.round(colors[index][0] * (1 - t) + colors[index + 1][0] * t);
        int g = (int) Math.round(colors[index][1] * (1 - t) + colors[index + 1][1] * t);
        int b = (int) Math.round(colors[index][2] * (1 - t) + colors[index + 1][2] * t);

        return TextColor.color(r, g, b);
    }
}
