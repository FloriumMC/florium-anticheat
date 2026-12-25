package dev.florium.anticheat.api.neural;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Unlabelled evidence shared by the game server and SaaS. */
public final class PassiveProfile {
    public static final long RETENTION_MILLIS = TimeUnit.DAYS.toMillis(30);
    public static final long UPLOAD_AGE_MILLIS = TimeUnit.HOURS.toMillis(1);
    public static final int ATTACKS_PER_REPORT = 15;
    public static final int REPORTS_PER_PAGE = 45;
    public static final int MAX_REPLAY_LENGTH = 400_000;

    private PassiveProfile() { }

    public static String nameKey(String name) {
        if (name == null || !name.matches("[a-zA-Z0-9_.-]{1,32}")
                || name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException("Invalid player name");
        }
        // The prefix also avoids reserved Windows filenames.
        return "player-" + name.toLowerCase(Locale.ROOT) + "-archive";
    }

    public record Summary(UUID playerId, String playerName, long updatedAt,
                          String activeModel, Map<String, List<Double>> models) { }

    public record Window(UUID id, long capturedAt, String detector, String featureSchema,
                         List<List<Double>> channels, List<String> scoreModelIds,
                         Map<String, List<Double>> fields) {
        public Window(UUID id, long capturedAt, String detector, String featureSchema,
                      List<List<Double>> channels, List<String> scoreModelIds) {
            this(id, capturedAt, detector, featureSchema, channels, scoreModelIds, null);
        }

        public boolean named() { return fields != null; }

        public int frames() {
            if (named()) return fields.isEmpty() ? 0 : fields.values().iterator().next().size();
            return channels.isEmpty() ? 0 : channels.getFirst().size();
        }

        public Window(UUID id, long capturedAt, String detector, String featureSchema, List<List<Double>> channels) {
            this(id, capturedAt, detector, featureSchema, channels, List.of());
        }
    }

    public record CombatReport(int attacks, List<Double> probabilities, String replay, List<String> scoreModelIds) {
        public CombatReport(int attacks, List<Double> probabilities, String replay) {
            this(attacks, probabilities, replay, List.of());
        }
    }

    public record Entry(Summary summary, Window window, String sourceServer, CombatReport report, Boolean cheatLabel) {
        public Entry(Summary summary, Window window, String sourceServer, CombatReport report) {
            this(summary, window, sourceServer, report, null);
        }
        public Entry(Summary summary, Window window, String sourceServer) {
            this(summary, window, sourceServer, null);
        }

        public String fileKey() {
            return window.capturedAt() + "-" + window.id();
        }
    }

    public record Card(UUID id, long capturedAt, String detector, String sourceServer,
                       int attacks, List<Double> probabilities, boolean hasReplay, Boolean cheatLabel,
                       List<String> scoreModelIds) {
        public Card(UUID id, long capturedAt, String detector, String sourceServer,
                    int attacks, List<Double> probabilities, boolean hasReplay, Boolean cheatLabel) {
            this(id, capturedAt, detector, sourceServer, attacks, probabilities, hasReplay, cheatLabel, List.of());
        }
        public Card(UUID id, long capturedAt, String detector, String sourceServer,
                    int attacks, List<Double> probabilities, boolean hasReplay) {
            this(id, capturedAt, detector, sourceServer, attacks, probabilities, hasReplay, null);
        }
        public static Card from(Entry entry) {
            Window window = entry.window();
            CombatReport report = entry.report();
            List<Double> scores = report == null
                    ? entry.summary().models().getOrDefault(window.detector() + "-model", List.of())
                    : report.probabilities();
            return new Card(window.id(), window.capturedAt(), window.detector(), entry.sourceServer(),
                    report == null ? 0 : report.attacks(), scores, report != null && report.replay() != null,
                    entry.cheatLabel(), report == null ? window.scoreModelIds() : report.scoreModelIds());
        }

        public String modelIdAt(int index) {
            if (scoreModelIds == null || scoreModelIds.size() != probabilities.size()) return null;
            String id = scoreModelIds.get(index);
            return id == null || id.isBlank() ? null : id;
        }
    }

    public record Page(Summary summary, Entry entry, int index, int total, List<Card> cards) {
        public Page(Summary summary, Entry entry, int index, int total) {
            this(summary, entry, index, total, List.of());
        }

        public Page {
            cards = cards == null ? List.of() : List.copyOf(cards);
        }
    }
}
