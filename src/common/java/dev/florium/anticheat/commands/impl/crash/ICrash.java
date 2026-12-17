package dev.florium.anticheat.commands.impl.crash;

import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import org.bukkit.entity.Player;

public interface ICrash {

    ArgumentSchema arguments();

    void process(Player target, ParsedArguments args);

    String name();
}
