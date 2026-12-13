package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 328 FR-011b — the already-loaded short-circuit ({@code RetrievalService.java:583-591})
 * must <b>not</b> clear a drift flag that an earlier load set.
 *
 * <h2>Why this is a separate test from the clear observer, on purpose</h2>
 *
 * Sabotaging the clear write-back proves it <b>runs</b> on the success arm. It says nothing about
 * whether the clear is <b>skipped</b> on the already-loaded arm — an extraction that "tidied" the
 * two arms into one uniform clear would satisfy every clear assertion while silently changing
 * behaviour, because the idempotency contract at {@code RetrievalService.java:101-105} promises that
 * a second load at the same generation reports the drift the first one found.
 *
 * <p>{@link LoadStoredIndexDriftClearObserverTest} deliberately uses two roots to <i>escape</i> this
 * arm; this test uses one root to <i>land on</i> it. A single fixture cannot serve both.
 *
 * <p>Observation is through status observables only, never the private fields and never reflection:
 * a surviving flag is visible as {@code PARTIAL} + {@code chain.generation_drift} + the unchanged
 * forced graph generation, because {@code status()} derives all three from the flag pair at
 * {@code :508-522}. That public shadow is what the javadoc's promise actually means to a caller.
 */
class LoadStoredIndexAlreadyLoadedNoClearTest {

    @TempDir
    Path projectRoot;

    @Test
    void reloadingTheSameGenerationLeavesAPreviouslyDetectedDriftIntact() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        DriftFixture.forceGraphGenerationDrift(projectRoot);
        RetrievalService service = IncompatibleIndexTestSupport.freshService(projectRoot);

        RetrievalStatus first = service.loadStoredIndex(projectRoot);
        assertThat(first.freshness())
                .as("precondition: the first load must set drift, or there is nothing for the "
                        + "short-circuit to preserve")
                .isEqualTo("PARTIAL");
        String driftedGraphGeneration = first.graphGenerationId();

        // Second call on the SAME root: Lucene is now at this root's manifest generation, so the
        // already-loaded predicate at :586-588 is true and the body returns status() immediately —
        // without re-opening Lucene and without touching the flag pair.
        RetrievalStatus second = service.loadStoredIndex(projectRoot);

        assertThat(second.freshness())
                .as("the short-circuit must report the drift the first load found; a uniform clear "
                        + "on this arm would make it FRESH and lose the finding")
                .isEqualTo("PARTIAL");
        assertThat(second.diagnostics())
                .extracting(Diagnostic::code)
                .as("the drift diagnostic survives the re-load")
                .contains(ChainDiagnosticCodes.GENERATION_DRIFT);
        assertThat(second.graphGenerationId())
                .as("and the companion generation id is unchanged, not reset to the manifest's")
                .isEqualTo(driftedGraphGeneration)
                .isEqualTo(DriftFixture.FORCED_GENERATION);
    }
}
