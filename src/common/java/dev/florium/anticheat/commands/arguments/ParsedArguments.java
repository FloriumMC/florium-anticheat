package dev.florium.anticheat.commands.arguments;

import java.util.Map;

public final class ParsedArguments {

    private final Map<CommandArgument<?>, Object> values;

    ParsedArguments(Map<CommandArgument<?>, Object> values) {
        this.values = Map.copyOf(values);
    }

    @SuppressWarnings("unchecked")
    public <T> T get(CommandArgument<T> argument) {
        if (!values.containsKey(argument)) {
            throw new IllegalArgumentException("Argument does not belong to this schema: " + argument.name());
        }
        return (T) values.get(argument);
    }
}
