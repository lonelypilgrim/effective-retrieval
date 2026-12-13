package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.testing.LuceneClassInitBootstrap;
import org.junit.jupiter.api.Test;

/**
 * ROADMAP #148 — proves the class-init bootstrap is actually WIRED, in the module where the
 * deadlock was observed.
 *
 * <p>The four lines that call {@code Class.forName} are not the fragile part of that fix. The
 * fragile part is the {@code META-INF/services} registration: it lives in another module's jar, it
 * is discovered reflectively, and it fails <b>silently</b> — a typo in the service file, a renamed
 * class, or a shading step that drops {@code META-INF/services} would all restore the original
 * hazard while every test in this repository still passed. Nothing else observes it.
 *
 * <p>This does not attempt to reproduce the deadlock. A repro would need two threads racing the
 * cyclic initializers in a fresh class loader, and if it regressed it would <b>hang the suite</b>
 * rather than fail it — reintroducing the exact 48-minute silence the fix exists to remove. Testing
 * that the preventative ran is the honest bargain here, and it is stated rather than glossed.
 */
class LuceneClassInitBootstrapTest {

    @Test
    void theBootstrapRanBeforeAnyTestInThisModule() {
        assertThat(LuceneClassInitBootstrap.executed())
                .as("LauncherSessionListener registration in retrieval-core-api's "
                        + "META-INF/services was not discovered — the #148 fix is inert")
                .isTrue();
    }

    @Test
    void everyLuceneClassInTheCycleWasInitialised() {
        // This module has Lucene on the classpath, so every name must resolve. A count below the
        // roster means a Lucene upgrade moved or renamed a class in the cycle and the bootstrap is
        // now initialising less than it claims — the failure mode that would otherwise reappear as
        // an intermittent hang months later.
        assertThat(LuceneClassInitBootstrap.loadedCount())
                .as("expected every class in %s to be present and initialised",
                        LuceneClassInitBootstrap.classNames())
                .isEqualTo(LuceneClassInitBootstrap.classNames().size());
    }

    @Test
    void reInitialisingWithLucenePresentIsSafeAndStillLoadsEverything() {
        // core-api's idempotency test can only exercise the Lucene-ABSENT path. This is the one
        // that matters: re-entering the cyclic initialisers on an already-initialised JVM must be
        // a no-op rather than a second race. (Cursor diff gate, Optional.)
        new LuceneClassInitBootstrap().launcherSessionOpened(null);

        assertThat(LuceneClassInitBootstrap.executed()).isTrue();
        assertThat(LuceneClassInitBootstrap.loadedCount())
                .isEqualTo(LuceneClassInitBootstrap.classNames().size());
    }
}
