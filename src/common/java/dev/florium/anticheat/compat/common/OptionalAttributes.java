package dev.florium.anticheat.compat.common;

import org.bukkit.attribute.Attribute;

/**
 * Resolves attributes added after the minimum supported Paper version without
 * leaving hard field references in the plugin bytecode.
 */
public final class OptionalAttributes {
    public static final Attribute ENTITY_INTERACTION_RANGE = resolve("ENTITY_INTERACTION_RANGE");

    public static final Attribute FRICTION_MODIFIER = resolve(
            "FRICTION_MODIFIER"
    );
    public static final Attribute AIR_DRAG_MODIFIER = resolve(
            "AIR_DRAG_MODIFIER"
    );
    public static final Attribute BOUNCINESS = resolve("BOUNCINESS");

    public static final Attribute SNEAKING_SPEED = resolve("SNEAKING_SPEED");
    public static final Attribute WATER_MOVEMENT_EFFICIENCY = resolve("WATER_MOVEMENT_EFFICIENCY");
    public static final Attribute MOVEMENT_EFFICIENCY = resolve("MOVEMENT_EFFICIENCY");
    public static final Attribute SCALE = resolve("SCALE");
    public static final Attribute MOVEMENT_SPEED = resolve("MOVEMENT_SPEED");
    public static final Attribute JUMP_STRENGTH = resolve("JUMP_STRENGTH");
    public static final Attribute GRAVITY = resolve("GRAVITY");
    public static final Attribute STEP_HEIGHT = resolve("STEP_HEIGHT");
    public static final Attribute FLYING_SPEED = resolve("FLYING_SPEED");

    private OptionalAttributes() {
    }

    private static Attribute resolve(String fieldName) {
        for (String candidate : new String[]{fieldName, "GENERIC_" + fieldName, "PLAYER_" + fieldName}) {
            try {
                Object value = Attribute.class.getField(candidate).get(null);
                if (value instanceof Attribute attribute) return attribute;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Attribute constants were renamed in 1.21.3.
            }
        }
        return null;
    }
}
