package dev.florium.anticheat.events;

import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction.Action;

public record EntityActionEvent(Action action) {}
