package dev.florium.anticheat.compat.v1_21_11;

import dev.florium.anticheat.compat.v1_21_9.Paper1219Adapter;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

public final class Paper12111Adapter extends Paper1219Adapter {
    private final Object component;
    private final Object defaultEffects;
    private final Method getOrDefault;
    private final Method speedMultiplier;

    public Paper12111Adapter() {
        try {
            Class<?> components = Class.forName("net.minecraft.core.component.DataComponents");
            Class<?> effects = Class.forName("net.minecraft.world.item.component.UseEffects");
            Class<?> componentType = Class.forName("net.minecraft.core.component.DataComponentType");
            component = components.getField("USE_EFFECTS").get(null);
            defaultEffects = effects.getField("DEFAULT").get(null);
            getOrDefault = Class.forName("net.minecraft.world.item.ItemStack")
                    .getMethod("getOrDefault", componentType, Object.class);
            speedMultiplier = effects.getMethod("speedMultiplier");
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unsupported Paper USE_EFFECTS API", exception);
        }
    }

    @Override public String name() { return "v1_21_11"; }

    @Override public double itemUseSpeedMultiplier(Player player) {
        if (!player.isHandRaised()) return 1.0;
        return multiplier(((CraftPlayer) player).getHandle().getUseItem());
    }

    @Override public double heldItemUseSpeed(Player player, boolean offHand) {
        var handle = ((CraftPlayer) player).getHandle();
        return multiplier(offHand ? handle.getOffhandItem() : handle.getMainHandItem());
    }

    private double multiplier(Object item) {
        try {
            Object effects = getOrDefault.invoke(item, component, defaultEffects);
            double value = ((Number) speedMultiplier.invoke(effects)).doubleValue();
            return Double.isFinite(value) ? Math.max(0, value) : 0.2F;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot read item use effects", exception);
        }
    }
}
