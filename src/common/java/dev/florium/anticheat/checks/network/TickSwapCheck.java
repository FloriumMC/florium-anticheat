package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.inventory.ItemStack;

public class TickSwapCheck extends Check {
    public TickSwapCheck(PlayerProfile profile) {
        super(profile, "tick_swap", Category.NETWORK, "Network (tick swap)", "Player swapping items on tick");
    }

    int lastSlot = -1;

    long swapTo = -1;
    long use = -1;
    long swapFrom = -1;

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent e) {
            if (e.getPacketType() == PacketType.Play.Client.HELD_ITEM_CHANGE) {
                WrapperPlayClientHeldItemChange packet = new WrapperPlayClientHeldItemChange(e);
                long now = profile.tickBase;

                if (use == -1) {
                    swapTo = now;
                    lastSlot = packet.getSlot();
                }
                else {
                    swapFrom = now;
                    double a = (now - swapTo);
                    double b = (now - use);
                    double f = ((a + b) / 2.0);
                    String flag = null;
                    if (f == 0) {
                        flag = "zero-tick";
                    }
                    if (flag != null) {
                        ItemStack stack = profile.getPlayer().getInventory().getItem(lastSlot);
                        alert("swapped=" + (stack == null ? "AIR" : stack.getType().name()) + ", reason=" + flag, 1, true);
                        profile.getPlayer().getInventory().setHeldItemSlot(lastSlot);
                        e.setCancelled(true);
                    }

                    swapFrom = -1;
                    swapTo = -1;
                    use = -1;
                }
            } else if (e.getPacketType() == PacketType.Play.Client.USE_ITEM) {
                use = profile.tickBase;
            }
        }
    }
}
