package dev.florium.anticheat.events;

import dev.florium.anticheat.checks.Check;
import lombok.Getter;
import lombok.Setter;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class CheckEvents {

    private static final System.Logger LOGGER = System.getLogger(
            CheckEvents.class.getName());

    private static final Set<String> REPORTED_FAILURES =
            ConcurrentHashMap.newKeySet();
    @Setter
    @Getter
    private static volatile boolean remoteEnabled = true;

    private CheckEvents() {}

    public static void clear() {
        REPORTED_FAILURES.clear();
        remoteEnabled = true;
    }

    public static void dispatch(Object event, Set<Check> checks) {
        if (!remoteEnabled) {
            return;
        }
        for (Check check : checks) {
            if (check.enabled) {
                try {
                    check.event(event);
                } catch (RuntimeException | LinkageError failure) {
                    reportFailure(check, event, failure);
                }
            }
        }
    }

    private static void reportFailure(
            Check listener,
            Object event,
            Throwable failure
    ) {
        String eventName = event == null
                ? "null"
                : event.getClass().getSimpleName();
        String key = listener.getClass().getName()
                + ':' + eventName
                + ':' + failure.getClass().getName();
        if (!REPORTED_FAILURES.add(key)) {
            return;
        }
        LOGGER.log(System.Logger.Level.WARNING,
                "Check " + listener.getClass().getSimpleName()
                        + " failed while handling " + eventName
                        + "; remaining checks will continue: "
                        + failure.getClass().getSimpleName()
                        + (failure.getMessage() == null
                        ? "" : ": " + failure.getMessage()),
                failure
        );
    }
}
