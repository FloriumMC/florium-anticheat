package dev.florium.anticheat.commands.arguments;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ArgumentSchema {

    private static final ArgumentSchema EMPTY = new ArgumentSchema(List.of());

    private final List<CommandArgument<?>> arguments;

    private ArgumentSchema(List<CommandArgument<?>> arguments) {
        boolean optionalSeen = false;
        for (CommandArgument<?> argument : arguments) {
            if (!argument.required()) {
                optionalSeen = true;
            } else if (optionalSeen) {
                throw new IllegalArgumentException("Required arguments cannot follow optional arguments");
            }
        }
        this.arguments = List.copyOf(arguments);
    }

    public static ArgumentSchema empty() {
        return EMPTY;
    }

    public static ArgumentSchema of(CommandArgument<?>... arguments) {
        return new ArgumentSchema(List.of(arguments));
    }

    public ParsedArguments parse(String[] input) throws ArgumentParseException {
        if (input.length > arguments.size()) {
            throw new ArgumentParseException("Лишний аргумент: " + input[arguments.size()]);
        }

        Map<CommandArgument<?>, Object> parsed = new IdentityHashMap<>();
        for (int index = 0; index < arguments.size(); index++) {
            CommandArgument<?> argument = arguments.get(index);
            if (index >= input.length) {
                if (argument.required()) {
                    throw new ArgumentParseException("Не указан аргумент <" + argument.name() + ">.");
                }
                parsed.put(argument, argument.defaultValue());
                continue;
            }

            try {
                parsed.put(argument, argument.parse(input[index]));
            } catch (ArgumentParseException exception) {
                throw new ArgumentParseException(
                        "Некорректный аргумент " + argument.name() + ": " + exception.getMessage());
            } catch (RuntimeException exception) {
                throw new ArgumentParseException(
                        "Некорректный аргумент " + argument.name() + ": " + input[index]);
            }
        }
        return new ParsedArguments(parsed);
    }

    public String usageSuffix() {
        StringBuilder usage = new StringBuilder();
        for (CommandArgument<?> argument : arguments) {
            usage.append(' ');
            if (argument.required()) {
                usage.append('<').append(argument.name()).append('>');
            } else {
                usage.append('[').append(argument.name()).append(']');
            }
        }
        return usage.toString();
    }

    public List<String> complete(String[] input) {
        int index = Math.max(0, input.length - 1);
        if (index >= arguments.size()) {
            return List.of();
        }

        String current = input.length == 0 ? "" : input[index];
        String normalized = current.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String suggestion : arguments.get(index).suggestions(current)) {
            if (suggestion.toLowerCase(Locale.ROOT).startsWith(normalized)) {
                result.add(suggestion);
            }
        }
        return new ArrayList<>(result);
    }
}
