package dev.florium.anticheat.manual;

import com.github.retrooper.packetevents.PacketEvents;
import org.bukkit.entity.Player;

public final class ManualDetectorTag {
    private ManualDetectorTag() { }
    public static String label(Player viewer, String detector) {
        try {
            var user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
        } catch (RuntimeException | LinkageError ignored) { }
        return text(detector);
    }
    public static String text(String detector) {
        if (!"aim".equals(detector) && !"crystal".equals(detector)) return "<gray>[" + detector.replaceAll("[^a-z0-9-]", "") + "]<reset> ";
        boolean crystal = "crystal".equals(detector);
        return (crystal ? "<light_purple>" : "<aqua>")
                + (crystal ? "[Crystal]" : "[Aim]") + "<reset> ";
    }
}
