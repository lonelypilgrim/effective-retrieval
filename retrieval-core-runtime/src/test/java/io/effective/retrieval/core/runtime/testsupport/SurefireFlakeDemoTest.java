package io.effective.retrieval.core.runtime.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * OPT-IN, DETERMINISTIC demonstration of the Surefire flake-reporting valve (Feature 208, AC4).
 *
 * <p>This fixture is DORMANT by default: its first executable line is an
 * {@code assumeTrue(Boolean.getBoolean("er.test.flakeDemo"))} gate, so a normal build SKIPS it and
 * reports {@code Flakes: 0} from it — it therefore cannot mask a real intermittent failure (a
 * permanently-active {@code Flakes: 1} demo would push a genuine flake to {@code Flakes: 2} and
 * visually swallow it). A {@code @Tag}+{@code excludedGroups} gate is deliberately NOT used:
 * surefire's {@code excludedGroups} wins over {@code groups}, so a tagged test would never run.
 *
 * <p>When ACTIVATED with {@code -Der.test.flakeDemo=true}, a process-{@code static} attempt counter
 * makes the method fail on attempt 1 and pass on the first rerun (attempt 2). With the parent
 * {@code rerunFailingTestsCount=2} this is surfaced as {@code Flakes: 1} and the build stays GREEN.
 * This is NOT a real flake — it is a controlled, deterministic fail-once-then-pass that exercises
 * the rerun valve. It relies on the default same-JVM/{@code reuseForks} behavior so the static
 * counter survives the rerun.
 */
final class SurefireFlakeDemoTest {

    private static final AtomicInteger ATTEMPT = new AtomicInteger();

    @Test
    void failsFirstAttemptThenPassesOnRerunWhenActivated() {
        assumeTrue(Boolean.getBoolean("er.test.flakeDemo"),
                "SurefireFlakeDemoTest is gated; activate AC4 with -Der.test.flakeDemo=true");

        int attempt = ATTEMPT.incrementAndGet();
        // Deterministic: attempt 1 fails, the first rerun (attempt 2) passes → surefire Flakes: 1.
        assertThat(attempt).isEqualTo(2);
    }
}
