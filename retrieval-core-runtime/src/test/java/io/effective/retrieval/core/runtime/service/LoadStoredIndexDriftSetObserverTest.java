package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 328 FR-011 — the co-located observer for the <b>set</b> drift write-back
 * ({@code RetrievalService.java:612-613}, post-extraction {@code ServiceHooks.recordGenerationDrift}).
 *
 * <h2>This is observation RELOCATION, not first proof</h2>
 *
 * ROADMAP #144 and the 326/327 close-out cells state that {@code driftDetectedOnLoad()} has no test
 * observing it true, and that an always-false implementation passes all 12,350 tests.
 * <b>Both legs were measured false</b> before this feature was specified:
 *
 * <ul>
 *   <li>Reader sabotage — {@code TraverseCallbacks.driftDetectedOnLoad()} stubbed to
 *       {@code return false;} — fails
 *       {@code GenerationParityContractTest.traverseAgainstDriftedSnapshotDoesNotShortCircuitToEmpty:146}.</li>
 *   <li>Writer sabotage — the set write-back deleted — fails <b>two</b> methods in that same
 *       class.</li>
 * </ul>
 *
 * <p>So drift is not, and never was, untested. What was true is narrower and is the gap this test
 * closes: <b>every one of those observers lives in the downstream {@code retrieval-tests} module.</b>
 * With the set write-back deleted, all <b>3,842</b> {@code retrieval-core-runtime} tests passed and
 * the module reported BUILD SUCCESS. Since feature 328 moves that write-back through a new seam, the
 * module that owns the code must be able to see it break — otherwise a broken extraction is green
 * everywhere the extraction is developed.
 *
 * <p>({@code SnapshotImportCrashMatrixTest.java:121} mentions {@code chain.generation_drift}, but
 * inside an or-clause that tolerates several codes; it asserts nothing about the write-back.)
 *
 * <p>Observation is through the public API only — {@code loadStoredIndex} then {@code status()} —
 * matching {@code ImpactSeamObserverGuardTest} and the downstream contract test. No seam spy, no
 * reflection.
 *
 * <p>Verified RED with the set write-back removed; transcript in
 * {@code specs/328-loadstoredindex-extraction-drift/evidence.md}.
 */
class LoadStoredIndexDriftSetObserverTest {

    @TempDir
    Path projectRoot;

    @Test
    void aDriftedSnapshotSetsTheFlagThatStatusReportsAsPartialWithTheDriftDiagnostic() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        DriftFixture.forceGraphGenerationDrift(projectRoot);
        RetrievalService service = IncompatibleIndexTestSupport.freshService(projectRoot);

        service.loadStoredIndex(projectRoot);
        RetrievalStatus status = service.status();

        // TQ-004: assert the exact vocabulary, never merely "not FRESH" — five of the eleven load
        // arms return a non-FRESH status for reasons that have nothing to do with drift, so
        // isNotEqualTo("FRESH") would pass against several unrelated regressions.
        assertThat(status.freshness())
                .as("the set write-back is what turns a later status() poll PARTIAL")
                .isEqualTo("PARTIAL");
        assertThat(status.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::severity, Diagnostic::producer)
                .as("the drift diagnostic must be surfaced by code, severity and producer")
                .contains(org.assertj.core.groups.Tuple.tuple(
                        ChainDiagnosticCodes.GENERATION_DRIFT, DiagnosticSeverity.WARN, "core-runtime"));
        assertThat(status.graphGenerationId())
                .as("status() reports the LOADED snapshot's generation, not the manifest's — the "
                        + "companion field written beside the flag")
                .isEqualTo(DriftFixture.FORCED_GENERATION);
        assertThat(status.artifactGenerationId())
                .as("and Lucene's own generation stays visible, so an agent sees BOTH sides")
                .isNotBlank()
                .isNotEqualTo(DriftFixture.FORCED_GENERATION);
    }

    @Test
    void anUndriftedSnapshotLeavesTheFlagClearSoStatusStaysFresh() throws Exception {
        // Negative control. Without it, an implementation that sets drift unconditionally would
        // satisfy the assertions above and this guard would certify its own null — the failure mode
        // features 318, 320 and 327 each hit in a different disguise.
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        RetrievalService service = IncompatibleIndexTestSupport.freshService(projectRoot);

        service.loadStoredIndex(projectRoot);
        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics())
                .extracting(Diagnostic::code)
                .doesNotContain(ChainDiagnosticCodes.GENERATION_DRIFT);
    }
}
