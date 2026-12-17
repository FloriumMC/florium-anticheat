package dev.florium.anticheat.api.config;

import java.util.*;
import java.util.regex.Pattern;

/** Grim-style threshold:interval. Punish uses the check's animated VL limit. */
public record CheckAction(int threshold, int interval, String type, String command) {
    private static final Pattern FORMAT = Pattern.compile(
            "(?:(\\d{1,9}):(\\d{1,9}) +)?\\[(alert|webhook|log|proxy|console|punish|local)](?: +(.+))?");
    public static final List<String> DEFAULT_COMMANDS = List.of("kick", "ban", "tempban", "mute", "tempmute", "warn");
    public static final String SHAME_BAN = "shame ban %player% {reason}";
    private static final Pattern ROOT = Pattern.compile("[a-zA-Z0-9_.-]+(?::[a-zA-Z0-9_.-]+)?");
    private static final Set<String> PRIVILEGED = Set.of(
            "op", "deop", "lp", "lpb", "lpv", "luckperms", "luckpermsbungee", "luckpermsvelocity",
            "perms", "permissions", "permission", "pex", "permissionsex", "groupmanager", "manuadd",
            "manuaddp", "mangaddp", "manpromote", "promote", "setrank", "rank", "usergroup",
            "execute", "sudo", "su", "runas", "runcommand", "dispatch", "console", "eval",
            "function", "schedule", "reload", "plugman", "plugmanx", "skript", "sk");

    public static CheckAction parse(String line) {
        if (line.length() > 512 || line.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid action");
        var match = FORMAT.matcher(line.strip());
        if (!match.matches()) throw new IllegalArgumentException("Expected N:M [action]");

        String type = match.group(3);
        boolean timed = match.group(1) != null;
        int threshold = timed ? Integer.parseInt(match.group(1)) : 1;
        int interval = timed ? Integer.parseInt(match.group(2)) : 1;
        String command = Objects.toString(match.group(4), "").strip().replaceFirst("^/+", "");

        if (threshold < 1) throw new IllegalArgumentException("Threshold must be positive");
        if (type.equals("local") && !line.equals("[local]"))
            throw new IllegalArgumentException("Expected [local] without arguments");
        if (type.equals("punish") && timed)
            throw new IllegalArgumentException("Punishment timing is set by the VL limit");

        boolean requiresCommand = type.equals("console") || type.equals("punish");
        if (requiresCommand && command.isEmpty()) throw new IllegalArgumentException("Missing command");
        if (!requiresCommand && !command.isEmpty()) throw new IllegalArgumentException("Unexpected command");
        return new CheckAction(threshold, interval, type, command);
    }

    public boolean fires(long count) {
        return count == threshold || count > threshold && interval > 0 && (count - threshold) % interval == 0;
    }

    /** A draft can be stored without authorizing it to run. */
    public boolean safeForWeb() {
        if (command.isEmpty()) return true;
        String root = command.split(" ", 2)[0];
        if (!ROOT.matcher(root).matches() || command.contains(";") || command.contains("|")
                || command.contains("&&") || command.chars().anyMatch(Character::isISOControl)) return false;
        String verb = root.substring(root.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
        return !PRIVILEGED.contains(verb);
    }

    public boolean permitted(List<String> allowed) {
        if (command.isEmpty()) return true;
        if (!safeForWeb()) return false;
        String[] words = command.split(" +", 4);
        if (DEFAULT_COMMANDS.contains(words[0]) && allowed.contains(words[0])
                && words.length >= 2 && words[1].equals("%player%")) return true;
        if (allowed.contains(SHAME_BAN) && words.length >= 3 && words[0].equals("shame")
                && words[1].equals("ban") && words[2].equals("%player%")) return true;
        // A custom template authorizes the whole literal line, never a command prefix.
        return !DEFAULT_COMMANDS.contains(command) && allowed.contains(command);
    }

    public static List<String> migrate(boolean webhook, List<String> commands) {
        var result = new ArrayList<String>();
        result.add("1:1 [alert]");
        if (webhook) result.add("1:1 [webhook]");
        for (String command : commands) if (!command.isBlank()) result.add("[punish] " + command.strip());
        return result;
    }
}
