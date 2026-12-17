package dev.florium.anticheat.api.events;

import lombok.Getter;
import lombok.Setter;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

@Getter
public final class FloriumFlagEvent extends Event implements Cancellable {

    private static final HandlerList handlers = new HandlerList();
    private final Player player;
    private final String check;
    private final String info;
    private final float vl;
    @Setter
    private boolean cancelled;
    @Getter
    private boolean experimental;

    public FloriumFlagEvent(Player player, String check, String info, float vl, boolean experimental) {
        super(true);
        this.player = player;
        this.check = check;
        this.info = info;
        this.vl = vl;
        this.experimental = experimental;
    }

    @SuppressWarnings("unused")
    public static HandlerList getHandlerList() {
        return handlers;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return handlers;
    }
}
