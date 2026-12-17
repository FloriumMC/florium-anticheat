package dev.florium.anticheat.commands.impl.crash.impl;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import dev.florium.anticheat.commands.arguments.ArgumentParseException;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ArgumentTypes;
import dev.florium.anticheat.commands.arguments.CommandArgument;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

public final class FallingCrash implements ICrash {

    private static final int DEFAULT_AMOUNT = 10;
    private static final int MAX_AMOUNT = 1_000_000;
    private static final List<String> BLOCK_SUGGESTIONS = List.of(
            "command_block", "stone", "sand", "gravel", "water", "lava", "barrier"
    );
    private static final CommandArgument<StateType> BLOCK = CommandArgument.optional(
            "block",
            StateTypes.COMMAND_BLOCK,
            FallingCrash::parseBlock,
            ignored -> BLOCK_SUGGESTIONS
    );
    private static final CommandArgument<Integer> AMOUNT = CommandArgument.optional(
            "amount",
            DEFAULT_AMOUNT,
            ArgumentTypes.integer(1, MAX_AMOUNT),
            ignored -> List.of("10", "100", "1000")
    );
    private static final ArgumentSchema ARGUMENTS = ArgumentSchema.of(BLOCK, AMOUNT);

    @Override
    public ArgumentSchema arguments() {
        return ARGUMENTS;
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        Location center = target.getLocation();
        WrappedBlockState blockState = args.get(BLOCK).createBlockState();
        int blockStateId = blockState.getGlobalId();
        AtomicInteger fakeEntityId = new AtomicInteger(2_000_000_000);

        for (int i = 0; i < args.get(AMOUNT); i++) {
            int entityId = fakeEntityId.getAndIncrement();
            Location spawnLocation = center.clone().add(
                    ThreadLocalRandom.current().nextDouble(-10.0, 10.0),
                    10.0,
                    ThreadLocalRandom.current().nextDouble(-10.0, 10.0)
            );

            WrapperPlayServerSpawnEntity packet = new WrapperPlayServerSpawnEntity(
                    entityId,
                    UUID.randomUUID(),
                    EntityTypes.FALLING_BLOCK,
                    SpigotConversionUtil.fromBukkitLocation(spawnLocation),
                    0.0F,
                    blockStateId,
                    null
            );
            PacketEvents.getAPI().getPlayerManager().sendPacketSilently(target, packet);
        }
    }

    private static StateType parseBlock(String input) throws ArgumentParseException {
        String name = input.toLowerCase(Locale.ROOT);
        StateType type = StateTypes.getByName(name);
        if (type == null && !name.contains(":")) {
            type = StateTypes.getByName("minecraft:" + name);
        }
        if (type == null) {
            throw new ArgumentParseException("блок «" + input + "» не найден.");
        }
        return type;
    }

    @Override
    public String name() {
        return "falling_block";
    }
}
