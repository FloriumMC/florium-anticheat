package dev.florium.anticheat.manual;

import java.util.Locale;

/**
 * A moderator decision for a captured combat replay.
 */
public enum ManualLabel {
    LEGIT,
    CHEAT,
    SKIP;

    public boolean isDatasetLabel() {
        return this == LEGIT || this == CHEAT;
    }

    public boolean isCheat() {
        if (!isDatasetLabel()) {
            throw new IllegalStateException(
                    "SKIP is not a dataset label");
        }
        return this == CHEAT;
    }

    public String directoryName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
