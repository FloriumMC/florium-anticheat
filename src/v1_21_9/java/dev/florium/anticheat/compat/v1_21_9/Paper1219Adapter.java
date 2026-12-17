package dev.florium.anticheat.compat.v1_21_9;

import dev.florium.anticheat.compat.v1_21.Paper121Adapter;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pose;
import org.bukkit.event.entity.CreatureSpawnEvent;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Mannequin API is isolated so 1.21-1.21.8 can use armor stand replays. */
public class Paper1219Adapter extends Paper121Adapter {
    private final Class<? extends LivingEntity> mannequin;
    private final Class<?> profile;
    private final Set<Pose> validPoses;

    public Paper1219Adapter() {
        try {
            mannequin = Class.forName("org.bukkit.entity.Mannequin").asSubclass(LivingEntity.class);
            profile = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile");
            validPoses = readValidPoses(mannequin, Paper1219Adapter::legacyValidPoses);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unsupported Paper mannequin API", exception);
        }
    }

    @Override public String name() { return "v1_21_9"; }

    @Override public boolean supportsMannequins(World world) {
        try {
            Collection<?> features = (Collection<?>) EntityType.class.getMethod("requiredFeatures")
                    .invoke(EntityType.valueOf("MANNEQUIN"));
            return world.getFeatureFlags().containsAll(features);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot read mannequin feature flags", exception);
        }
    }

    @Override public LivingEntity spawnMannequin(Location location, UUID id, String name,
            Component description, Consumer<LivingEntity> configure) {
        return location.getWorld().spawn(location, mannequin, CreatureSpawnEvent.SpawnReason.CUSTOM, entity -> {
            configure.accept(entity);
            try {
                mannequin.getMethod("setNoPhysics", boolean.class).invoke(entity, true);
                mannequin.getMethod("setImmovable", boolean.class).invoke(entity, true);
                Object builder = profile.getMethod("resolvableProfile").invoke(null);
                Class<?> builderType = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile$Builder");
                if (id != null) builderType.getMethod("uuid", UUID.class).invoke(builder, id);
                else builderType.getMethod("name", String.class).invoke(builder, name);
                mannequin.getMethod("setProfile", profile).invoke(entity, builderType.getMethod("build").invoke(builder));
                mannequin.getMethod("setDescription", Component.class).invoke(entity, description);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Cannot configure replay mannequin", exception);
            }
        });
    }

    @Override public void applyMannequinPose(LivingEntity entity, Pose pose) {
        if (!mannequin.isInstance(entity) || entity.getPose() == pose) return;
        if (validPoses.contains(pose)) entity.setPose(pose, true);
    }

    static Set<Pose> readValidPoses(Class<?> mannequin, Supplier<Collection<?>> legacy)
            throws ReflectiveOperationException {
        Collection<?> poses;
        try {
            poses = (Collection<?>) mannequin.getMethod("validPoses").invoke(null);
        } catch (NoSuchMethodException missingApi) {
            // Paper exposed the Bukkit accessor only in 1.21.11. The underlying
            // vanilla set is available on mannequin servers starting with 1.21.9.
            poses = legacy.get();
        }
        EnumSet<Pose> supported = EnumSet.noneOf(Pose.class);
        for (Object pose : poses) {
            if (pose instanceof Enum<?> value) {
                // CraftBukkit calls vanilla CROUCHING "SNEAKING".
                String name = value.name().equals("CROUCHING") ? "SNEAKING" : value.name();
                try { supported.add(Pose.valueOf(name)); }
                catch (IllegalArgumentException ignored) { /* Unknown Bukkit pose. */ }
            }
        }
        return Set.copyOf(supported);
    }

    private static Collection<?> legacyValidPoses() {
        try {
            return (Collection<?>) Class.forName("net.minecraft.world.entity.decoration.Mannequin")
                    .getField("VALID_POSES").get(null);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot read legacy mannequin poses", exception);
        }
    }
}
