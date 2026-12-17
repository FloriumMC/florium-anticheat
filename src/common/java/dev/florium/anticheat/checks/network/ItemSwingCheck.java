package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.ClientTickEvent;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Material;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class ItemSwingCheck extends Check {
    public ItemSwingCheck(PlayerProfile profile) {
        super(profile, "item_swing", Category.NETWORK, "Network (item swing)", "Missing animation after item use");
    }

    private boolean receivedAnimation;
    private long usedItem = -1;

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent e) {
            if (e.getPacketType() == PacketType.Play.Client.USE_ITEM) {
                WrapperPlayClientUseItem useItem = new WrapperPlayClientUseItem(e);
                EquipmentSlot slot = useItem.getHand() == InteractionHand.MAIN_HAND
                        ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
                ItemStack item = profile.getPlayer().getInventory().getItem(slot);
                if (item.getType() == Material.ENDER_PEARL && !profile.getPlayer().hasCooldown(item.getType())) {
                    usedItem = profile.tickBase;
                    receivedAnimation = false;
                }
            } else if (e.getPacketType() == PacketType.Play.Client.ANIMATION) {
                this.receivedAnimation = true;
            }
        } else if (event == ClientTickEvent.INSTANCE) {
            if (usedItem != -1 && profile.tickBase - usedItem > 10) {
                if (!receivedAnimation) {
                    alert("Missing pearl swing", 1);
                }
                usedItem = -1;
            }
        }
    }

    @Override
    protected boolean localShuffle() {
        return true;
    }

}
