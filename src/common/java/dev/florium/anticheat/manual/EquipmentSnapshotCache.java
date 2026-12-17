package dev.florium.anticheat.manual;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.Base64;

/** Owned by one player's region. Retains copies so in-place item changes are detected. */
final class EquipmentSnapshotCache {
    private final ItemStack[] previous = new ItemStack[6];
    private final String[] encoded = {"", "", "", "", "", ""};
    private ManualReplay.EquipmentSnapshot snapshot = ManualReplay.EquipmentSnapshot.empty();

    ManualReplay.EquipmentSnapshot snapshot(ItemStack[] items) {
        if (items.length != 6) throw new IllegalArgumentException("Expected six equipment slots");
        boolean changed = false;
        for (int slot = 0; slot < items.length; slot++) {
            ItemStack item = items[slot];
            if (item != null) {
                Material type = item.getType();
                if (type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) item = null;
            }
            if (dev.florium.anticheat.compat.common.ServerCompatibility.get().sameEquipment(previous[slot], item)) continue;
            String value = item == null ? "" : Base64.getEncoder().encodeToString(item.serializeAsBytes());
            previous[slot] = item == null ? null : item.clone();
            encoded[slot] = value;
            changed = true;
        }
        if (changed) snapshot = new ManualReplay.EquipmentSnapshot(
                encoded[0], encoded[1], encoded[2], encoded[3], encoded[4], encoded[5]);
        return snapshot;
    }
}
