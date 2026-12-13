package io.effective.retrieval.core.runtime.testsupport;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Shared test-support helper (Feature 208) that polls a boolean condition until it
 * becomes {@code true} or a host-tunable deadline elapses, replacing fixed
 * {@code Thread.sleep(n)} + attempt-counter poll loops in the async/MCP tests.
 *
 * <p>Lives in the neutral {@code testsupport} package and ships in the existing
 * {@code retrieval-core-runtime} test-jar, so {@code retrieval-mcp} consumes it via
 * the already-declared {@code test-jar} dependency (no new cross-module dep).
 *
 * <p>The effective timeout is {@code baseTimeout × multiplier}, where the multiplier
 * is read from the system property {@code er.test.await.timeout.multiplier} and
 * defaults to {@code 1.0} when unset, blank, non-numeric, or {@code ≤ 0}. A loaded
 * host can scale every wait at once via {@code -Der.test.await.timeout.multiplier=N}.
 */
public final class AwaitUntil {

    /** System property scaling the base timeout of every await (default {@code 1.0}). */
    public static final String MULTIPLIER_PROPERTY = "er.test.await.timeout.multiplier";

    private static final long POLL_INTERVAL_MS = 10L;

    private AwaitUntil() {
    }

    /**
     * Polls {@code condition} at a small fixed interval, returning as soon as it is
     * {@code true}. Returns promptly (without sleeping) when the condition is already
     * true. Throws {@link TimeoutException} with an exact message when the effective
     * deadline (base × multiplier) passes without the condition becoming true.
     *
     * @param condition   the boolean condition to await
     * @param baseTimeout the base timeout, scaled by the multiplier property
     */
    public static void awaitUntil(Supplier<Boolean> condition, Duration baseTimeout) {
        long baseMs = baseTimeout.toMillis();
        double multiplier = effectiveMultiplier();
        long effectiveMs = (long) (baseMs * multiplier);
        long deadlineNanos = System.nanoTime() + effectiveMs * 1_000_000L;

        while (true) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            if (System.nanoTime() >= deadlineNanos) {
                throw new TimeoutException(
                        "awaitUntil condition not met within " + effectiveMs + " ms (base="
                                + baseMs + " ms, multiplier=" + multiplier + ")");
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("awaitUntil interrupted while polling", e);
            }
        }
    }

    private static double effectiveMultiplier() {
        String raw = System.getProperty(MULTIPLIER_PROPERTY);
        if (raw == null || raw.isBlank()) {
            return 1.0;
        }
        try {
            double parsed = Double.parseDouble(raw.trim());
            return parsed > 0 ? parsed : 1.0;
        } catch (NumberFormatException e) {
            return 1.0;
        }
    }

    /** Thrown when an {@link #awaitUntil} deadline passes without the condition becoming true. */
    public static final class TimeoutException extends RuntimeException {
        TimeoutException(String message) {
            super(message);
        }
    }
}
