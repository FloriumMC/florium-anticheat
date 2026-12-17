package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Set;

public class InventoryMovementCheck extends Check {
    public InventoryMovementCheck(PlayerProfile profile) {
        super(profile, "invmove", Category.NETWORK, "Network (invmove)", "Player moving while any screen opened");
        localCfg.put("player_input", true);
        localCfg.put("closed_no_active", true);
    }

    private boolean openedGui = false;
    private int lastKnownGui = -1;
    private boolean lastKnownMovement = false;
    private long lastClick = -1;
    private final Set<Integer> clickOffsets = new HashSet<>();
    private int clickCount;

    @Override
    public void event(Object event) {
        if (event instanceof InventoryClickEvent p) {
            if (!p.getWhoClicked().getUniqueId().equals(profile.getPlayer().getUniqueId()) || p.isCancelled()) return;

            org.bukkit.GameMode mode = profile.getPlayer().getGameMode();
            if (mode == org.bukkit.GameMode.CREATIVE || mode == org.bukkit.GameMode.SPECTATOR) return;
            if (p.getSlot() < 0) return;
            ItemStack clicked = p.getCurrentItem();

            if (lastClick == -1) lastClick = profile.tickBase;

            if (((clicked != null && !clicked.isEmpty()) || !p.getCursor().isEmpty()) && p.getAction() != InventoryAction.DROP_ALL_SLOT
                    && p.getAction() != InventoryAction.DROP_ONE_SLOT
                    && p.getAction() != InventoryAction.DROP_ALL_CURSOR
                    && p.getAction() != InventoryAction.DROP_ONE_CURSOR
                    && !p.getCursor().isSimilar(clicked) // фикс двойного клика для быстрого перемещения предметов в инв
            ) {
                clickCount++;
                clickOffsets.add((int) (profile.tickBase - lastClick));
            }
            if (clickCount >= 2) {
                int distinct = clickOffsets.size();
                double ratio = (double) distinct / clickCount;
                if (ratio < 0.8) {
                    p.setCancelled(true);
                    closeGui();
                    alert(String.format("pattern analysis (unique %s/%s) [%.1f]", distinct, clickCount, ratio), 1, true);
                    clearClicks();
                }
            }
        } else if (event instanceof PacketReceiveEvent p) {
            if (p.getPacketType() == PacketType.Play.Client.CLOSE_WINDOW) {
                openedGui = false;
                lastKnownGui = -1;
                lastClick = -1;
                clearClicks();
            } else if (p.getPacketType() == PacketType.Play.Client.PLAYER_INPUT) {
                WrapperPlayClientPlayerInput input = new WrapperPlayClientPlayerInput(p);
                lastKnownMovement = input.isBackward() || input.isForward() || input.isJump() || input.isShift() || input.isLeft() || input.isRight();
                if (openedGui && lastKnownMovement && (boolean) localCfg.get("player_input") && !profile.getPlayer().isGliding() && !profile.getPlayer().isInsideVehicle()) {
                    closeGui();
                }
            }
        } else if (event instanceof PacketSendEvent p) {
            if (p.getPacketType() == PacketType.Play.Server.OPEN_WINDOW) {
                WrapperPlayServerOpenWindow window = new WrapperPlayServerOpenWindow(p);
                lastKnownGui = window.getContainerId();
            } else if (p.getPacketType() == PacketType.Play.Server.CLOSE_WINDOW) {
                lastKnownGui = -1;
                openedGui = false;
            }
        }
    }

    private void clearClicks() {
        clickOffsets.clear();
        clickCount = 0;
    }

    private void closeGui() {
        profile.getPlayer().closeInventory();
        PacketEvents.getAPI().getPlayerManager().sendPacketSilently(profile.getPlayer(), new WrapperPlayServerCloseWindow(lastKnownGui));
        openedGui = false;
        lastKnownGui = -1;
        clearClicks();
    }
}
