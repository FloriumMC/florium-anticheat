package dev.florium.anticheat.network.packets;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.nbt.*;
import com.github.retrooper.packetevents.protocol.world.biome.Biome;
import com.github.retrooper.packetevents.protocol.world.biome.Biomes;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionType;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.mappings.SynchronizedRegistriesHandler.RegistryEntry;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.google.gson.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.Map;

/** PacketEvents' private modern serializer requires Adventure APIs absent on Paper 1.16.5. */
public final class LegacyPacketComponents {
    private LegacyPacketComponents() {}

    public static Component read(PacketWrapper<?> packet) {
        return GsonComponentSerializer.gson().deserialize(packet.readString(packet.getMaxMessageLength()));
    }

    public static void write(PacketWrapper<?> packet, Component component) {
        packet.writeString(GsonComponentSerializer.gson().serialize(component), packet.getMaxMessageLength());
    }

    public static boolean isLegacyServer() {
        return PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_17);
    }

    public static void initializeRegistries(Map<ResourceLocation, RegistryEntry<?>> entries) {
        // These are the only network-synchronized registries present in 1.16.
        var biomes = new RegistryEntry<>(Biomes.getRegistry(), Biome.CODEC);
        var dimensions = new RegistryEntry<>(DimensionTypes.getRegistry(), DimensionType.CODEC);
        entries.put(biomes.getRegistryKey(), biomes);
        entries.put(dimensions.getRegistryKey(), dimensions);
    }

    public static void log(java.util.logging.Level level, ComponentLike message, Throwable failure) {
        java.util.logging.Logger.getLogger("packetevents").log(level,
                LegacyComponentSerializer.legacySection().serialize(message.asComponent()), failure);
    }

    /** Modern registry defaults contain NBT text even when the server sends only JSON text. */
    public static Component readNbt(NBT value, PacketWrapper<?> packet) {
        return value == null ? null : GsonComponentSerializer.gson().deserialize(json(value).toString());
    }

    private static JsonElement json(NBT value) {
        if (value instanceof NBTString text) return new JsonPrimitive(text.getValue());
        if (value instanceof NBTNumber number) return new JsonPrimitive(number.getAsNumber());
        if (value instanceof NBTList<?> list) {
            JsonArray array = new JsonArray();
            for (NBT tag : list.getTags()) array.add(json(tag));
            return array;
        }
        if (value instanceof NBTCompound compound) {
            JsonObject object = new JsonObject();
            compound.getTags().forEach((key, tag) -> {
                // NBT stores component decoration booleans as bytes.
                if (tag instanceof NBTNumber number && switch (key) {
                    case "bold", "italic", "underlined", "strikethrough", "obfuscated" -> true;
                    default -> false;
                }) object.addProperty(key, number.getAsByte() != 0);
                else object.add(key, json(tag));
            });
            return object;
        }
        throw new IllegalArgumentException("Unsupported component NBT: " + value.getType());
    }
}
