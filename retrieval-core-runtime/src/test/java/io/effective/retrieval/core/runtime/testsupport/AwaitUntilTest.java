package io.effective.retrieval.core.runtime.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.testing.Sequential;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Unit test for {@link AwaitUntil} (Feature 208, AC2).
 *
 * <p>Timing assertions are deliberately UPPER-ONLY / generous (critique N2) so the
 * helper's own test is not itself meta-flaky: a fast path must never fail a lower
 * bound, and the timeout window's upper slack is generous and multiplier-scaled so a
 * loaded host does not trip it.
 */
@Sequential // mutates System properties (await timeout multiplier)
final class AwaitUntilTest {

    private static final String MULTIPLIER_PROPERTY = "er.test.await.timeout.multiplier";

    @AfterEach
    void clearMultiplierProperty() {
        System.clearProperty(MULTIPLIER_PROPERTY);
    }

    @Test
    void returnsPromptlyWhenConditionAlreadyTrue() {
        long start = System.nanoTime();

        AwaitUntil.awaitUntil(() -> true, Duration.ofSeconds(10));

        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        // Upper bound only: an already-true condition must return well under one poll
        // interval + generous slack, and must NOT consume the 10s base budget.
        assertThat(elapsedMs).isLessThan(500L);
    }

    @Test
    void returnsOnceConditionBecomesTrue() {
        AtomicInteger probes = new AtomicInteger();
        // Becomes true on the 3rd probe; the helper must observe it and return.
        AwaitUntil.awaitUntil(() -> probes.incrementAndGet() >= 3, Duration.ofSeconds(5));

        assertThat(probes.get()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void throwsExactTimeoutTypeAndMessageWhenNeverTrue() {
        Duration base = Duration.ofMillis(200);

        assertThatThrownBy(() -> AwaitUntil.awaitUntil(() -> false, base))
                .isExactlyInstanceOf(AwaitUntil.TimeoutException.class)
                .hasMessage("awaitUntil condition not met within 200 ms (base=200 ms, multiplier=1.0)");
    }

    @Test
    void throwsWithinTheEffectiveTimeoutWindow() {
        Duration base = Duration.ofMillis(200);
        long start = System.nanoTime();

        assertThatThrownBy(() -> AwaitUntil.awaitUntil(() -> false, base))
                .isExactlyInstanceOf(AwaitUntil.TimeoutException.class);

        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        // Lower bound: must not throw before the contractual effective timeout (200ms).
        assertThat(elapsedMs).isGreaterThanOrEqualTo(200L);
        // Upper bound: effective + generous slack (>= 2x base). Generous to stay robust
        // on loaded hosts.
        assertThat(elapsedMs).isLessThanOrEqualTo(200L + 800L);
    }

    @Test
    void multiplierScalesTheEffectiveDeadline() {
        System.setProperty(MULTIPLIER_PROPERTY, "3");
        Duration base = Duration.ofMillis(200);
        long start = System.nanoTime();

        assertThatThrownBy(() -> AwaitUntil.awaitUntil(() -> false, base))
                .isExactlyInstanceOf(AwaitUntil.TimeoutException.class)
                .hasMessage("awaitUntil condition not met within 600 ms (base=200 ms, multiplier=3.0)");

        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        // Scaled effective timeout = 200 * 3 = 600ms (lower bound), plus multiplier-scaled
        // generous upper slack so a loaded host does not trip the ceiling.
        assertThat(elapsedMs).isGreaterThanOrEqualTo(600L);
        assertThat(elapsedMs).isLessThanOrEqualTo(600L + (800L * 3L));
    }

    @Test
    void blankOrInvalidMultiplierFallsBackToOne() {
        System.setProperty(MULTIPLIER_PROPERTY, "not-a-number");
        Duration base = Duration.ofMillis(200);

        assertThatThrownBy(() -> AwaitUntil.awaitUntil(() -> false, base))
                .isExactlyInstanceOf(AwaitUntil.TimeoutException.class)
                .hasMessage("awaitUntil condition not met within 200 ms (base=200 ms, multiplier=1.0)");
    }

    @Test
    void nonPositiveMultiplierFallsBackToOne() {
        System.setProperty(MULTIPLIER_PROPERTY, "-2");
        Duration base = Duration.ofMillis(200);

        assertThatThrownBy(() -> AwaitUntil.awaitUntil(() -> false, base))
                .isExactlyInstanceOf(AwaitUntil.TimeoutException.class)
                .hasMessage("awaitUntil condition not met within 200 ms (base=200 ms, multiplier=1.0)");
    }
}
