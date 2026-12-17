package dev.florium.anticheat.api.neural;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.Predicate;

/** Shared argument grammar for the plugin and SaaS console. */
public record TrainingOptions(String detector, int epochs, String model, boolean status, boolean retrain) {
    public static TrainingOptions parse(String[] args, Predicate<String> isDetector) {
        if (args.length == 0) throw new IllegalArgumentException("usage");
        if ("status".equalsIgnoreCase(args[0])) {
            if (args.length == 1) return new TrainingOptions(null, 0, null, true, false);
            if (args.length == 2 && isDetector.test(args[1])) {
                return new TrainingOptions(args[1].toLowerCase(Locale.ROOT), 0, null, true, false);
            }
            throw new IllegalArgumentException("usage");
        }
        if (!isDetector.test(args[0]) || args.length < 2) throw new IllegalArgumentException("usage");
        String detector = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && "status".equalsIgnoreCase(args[1])) {
            return new TrainingOptions(detector, 0, null, true, false);
        }

        int end = modelEnd(args);
        String model = String.join(" ", Arrays.copyOfRange(args, 1, end));
        if (model.startsWith("\"")) {
            model = model.substring(1, model.length() - 1);
        } else if (model.equalsIgnoreCase("auto") || model.equalsIgnoreCase("retrain")
                || model.equalsIgnoreCase("status") || model.equalsIgnoreCase("preview")
                || model.matches("[+-]?[0-9]+")) {
            throw new IllegalArgumentException("usage");
        }
        if (model.isBlank() || model.indexOf('"') >= 0) throw new IllegalArgumentException("usage");

        int epochs = 0;
        boolean epochsSpecified = false;
        boolean retrain = false;
        for (int i = end; i < args.length; i++) {
            if ("retrain".equalsIgnoreCase(args[i])) {
                if (retrain) throw new IllegalArgumentException("usage");
                retrain = true;
            } else {
                if (epochsSpecified) throw new IllegalArgumentException("usage");
                epochs = parseEpochs(args[i]);
                epochsSpecified = true;
            }
        }
        return new TrainingOptions(detector, validateEpochs(epochs), model, false, retrain);
    }

    public static int modelEnd(String[] args) {
        if (!args[1].startsWith("\"")) return 2;
        for (int i = 1; i < args.length; i++) {
            if (args[i].endsWith("\"") && (i > 1 || args[i].length() > 1)) return i + 1;
        }
        throw new IllegalArgumentException("usage");
    }

    private static int parseEpochs(String value) {
        return "auto".equalsIgnoreCase(value) ? 0 : Integer.parseInt(value);
    }

    private static int validateEpochs(int epochs) {
        if (epochs < 0 || epochs > 2000) throw new IllegalArgumentException("epochs");
        return epochs;
    }
}
