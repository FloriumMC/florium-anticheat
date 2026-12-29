package dev.florium.anticheat.events;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.saas.RosterSync;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class CheckEvents {

    private static final System.Logger LOGGER = System.getLogger(
            CheckEvents.class.getName());

    private static final Set<String> REPORTED_FAILURES =
            ConcurrentHashMap.newKeySet();
    private static volatile RosterSync license;
    private static volatile boolean panelEnabled = true;

    private CheckEvents() {}

    /** The optional presence panel may pause a licensed server, never authorize one. */
    public static void bindLicense(RosterSync session) {
        license = java.util.Objects.requireNonNull(session);
    }

    public static boolean isPanelEnabled() { return panelEnabled; }
    public static void setRemoteEnabled(boolean enabled) { panelEnabled = enabled; }

    public static boolean isRemoteEnabled() {
        var current = license;
        return panelEnabled && current != null && current.licensed();
    }

    public static void clear() {
        license = null;
        REPORTED_FAILURES.clear();
        panelEnabled = true;
    }

    public static void dispatch(Object event, Set<Check> checks) {
        if (!isRemoteEnabled()) {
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
