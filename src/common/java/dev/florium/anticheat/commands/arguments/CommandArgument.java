package dev.florium.anticheat.commands.arguments;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

public final class CommandArgument<T> {

    private final String name;
    private final boolean required;
    private final T defaultValue;
    private final Parser<T> parser;
    private final Function<String, List<String>> suggestions;

    private CommandArgument(
            String name,
            boolean required,
            T defaultValue,
            Parser<T> parser,
            Function<String, List<String>> suggestions
    ) {
        this.name = Objects.requireNonNull(name, "name");
        this.required = required;
        this.defaultValue = defaultValue;
        this.parser = Objects.requireNonNull(parser, "parser");
        this.suggestions = Objects.requireNonNull(suggestions, "suggestions");
    }

    public static <T> CommandArgument<T> required(String name, Parser<T> parser) {
        return required(name, parser, ignored -> List.of());
    }

    public static <T> CommandArgument<T> required(
            String name,
            Parser<T> parser,
            Function<String, List<String>> suggestions
    ) {
        return new CommandArgument<>(name, true, null, parser, suggestions);
    }

    public static <T> CommandArgument<T> optional(String name, T defaultValue, Parser<T> parser) {
        return optional(name, defaultValue, parser, ignored -> List.of());
    }

    public static <T> CommandArgument<T> optional(
            String name,
            T defaultValue,
            Parser<T> parser,
            Function<String, List<String>> suggestions
    ) {
        return new CommandArgument<>(name, false, defaultValue, parser, suggestions);
    }

    String name() {
        return name;
    }

    boolean required() {
        return required;
    }

    T defaultValue() {
        return defaultValue;
    }

    T parse(String input) throws ArgumentParseException {
        return parser.parse(input);
    }

    List<String> suggestions(String input) {
        return suggestions.apply(input);
    }

    @FunctionalInterface
    public interface Parser<T> {
        T parse(String input) throws ArgumentParseException;
    }
}
