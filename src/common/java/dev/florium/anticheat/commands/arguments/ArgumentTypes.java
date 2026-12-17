package dev.florium.anticheat.commands.arguments;

public final class ArgumentTypes {

    private ArgumentTypes() {
    }

    public static CommandArgument.Parser<Integer> integer(int minimum, int maximum) {
        if (minimum > maximum) {
            throw new IllegalArgumentException("minimum cannot exceed maximum");
        }
        return input -> {
            final int value;
            try {
                value = Integer.parseInt(input);
            } catch (NumberFormatException exception) {
                throw new ArgumentParseException("ожидалось целое число, получено «" + input + "».");
            }
            if (value < minimum || value > maximum) {
                throw new ArgumentParseException(
                        "число должно быть от " + minimum + " до " + maximum + ".");
            }
            return value;
        };
    }
}
