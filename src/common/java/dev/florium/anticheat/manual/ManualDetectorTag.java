package dev.florium.anticheat.manual;

import org.bukkit.entity.Player;

public final class ManualDetectorTag {
    private ManualDetectorTag() { }

    public static String label(Player viewer, String detector) {
        return text(detector);
    }

    public static String text(String detector) {
        var name = detector != null && detector.matches("[a-z][a-z0-9-]{0,39}")
                ? Character.toUpperCase(detector.charAt(0)) + detector.substring(1) : "ML";
        return "<aqua>[" + name + "]<reset> ";
    }
}
