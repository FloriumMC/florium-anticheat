package dev.florium.anticheat.text;

import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

/** Only strings cross this boundary: Paper 1.16.5 supplies Adventure 4.7. */
public final class MessageRenderer {
    private static final MiniMessage PARSER = MiniMessage.miniMessage();
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();

    private MessageRenderer() {}

    public static String renderJson(String input) {
        return JSON.serialize(PARSER.deserialize(input));
    }
}
