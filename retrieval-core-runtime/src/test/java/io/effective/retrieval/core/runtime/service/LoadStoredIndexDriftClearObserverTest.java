package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 328 FR-011a — the co-located observer for the <b>clear</b> drift write-back
 * ({@code RetrievalService.java:623-624}, post-extraction {@code ServiceHooks.clearGenerationDrift}).
 *
 * <h2>Why the obvious fixture cannot work, and what this one does instead</h2>
 *
 * The natural recipe — load a drifted tree, repair it, load again — <b>cannot reach the clear</b>.
 * {@code artifactSearch.load(workspace)} at {@code :595} runs <i>before</i> the drift check at
 * {@code :610}, so after a drifted load Lucene already sits at that root's manifest generation and
 * the second call short-circuits on the already-loaded arm ({@code :586-591}) — the very arm
 * {@link LoadStoredIndexAlreadyLoadedNoClearTest} requires to leave drift <b>set</b>. Copying the
 * tree fails identically, because a copy preserves the manifest generation id.
 *
 * <p>This fixture uses <b>two independently indexed roots</b>, whose generation ids differ because
 * each is minted as {@code "generation-" + UUID.randomUUID()}
 * ({@code IndexingCoordinator.java:1468-1470}):
 *
 * <ol>
 *   <li>Index A and B independently; force drift on A only.</li>
 *   <li>Build the service with its {@code projectRoot} <b>field</b> set to B — {@code status()}
 *       resolves the manifest from the field, not from the {@code loadStoredIndex} parameter, which
 *       shadows it.</li>
 *   <li>{@code loadStoredIndex(A)} → arm 9, drift set.</li>
 *   <li>{@code loadStoredIndex(B)} → Lucene now sits at A's generation, which differs from B's
 *       manifest generation, so the already-loaded predicate at {@code :586-588} is false and arm 7
 *       is <b>provably</b> bypassed; B's snapshot and Lucene agree, so arm 10 runs and clears.</li>
 * </ol>
 *
 * <p>The corpus cannot substitute for this test: arms 7 and 10 both {@code return status()}, so when
 * the flag was already {@code false} their bytes are identical. Only a service that has drift set
 * and then clears it can show the clear happening.
 *
 * <p>Like its sibling, this <b>relocates</b> observation into the owning module — the measured gap
 * is that all 3,842 {@code retrieval-core-runtime} tests passed with a drift write-back deleted. It
 * is not a claim that drift was untested; the downstream
 * {@code GenerationParityContractTest.java:98-152} already covers both legs.
 *
 * <p>Verified RED with the clear write-backs removed; transcript in
 * {@code specs/328-loadstoredindex-extraction-drift/evidence.md}.
 */
class LoadStoredIndexDriftClearObserverTest {

    @TempDir
    Path driftedRoot;

    @TempDir
    Path healthyRoot;

    @Test
    void loadingAHealthyRootAfterADriftedOneClearsTheFlagAndReturnsFresh() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(driftedRoot);
        IncompatibleIndexTestSupport.stageFreshIndex(healthyRoot);
        DriftFixture.forceGraphGenerationDrift(driftedRoot);
        // The field is the healthy root; the drifted root is only ever a parameter.
        RetrievalService service = IncompatibleIndexTestSupport.freshService(healthyRoot);

        RetrievalStatus drifted = service.loadStoredIndex(driftedRoot);
        assertThat(drifted.freshness())
                .as("precondition: the first load must actually set drift, or the clear has nothing "
                        + "to clear and this test passes vacuously")
                .isEqualTo("PARTIAL");
        assertThat(drifted.diagnostics()).extracting(Diagnostic::code)
                .contains(ChainDiagnosticCodes.GENERATION_DRIFT);

        RetrievalStatus repaired = service.loadStoredIndex(healthyRoot);

        assertThat(repaired.freshness())
                .as("arm 10 cleared the flag, so the status it returns is FRESH; with the clear "
                        + "removed the flag survives and status() reports PARTIAL instead")
                .isEqualTo("FRESH");
        assertThat(repaired.diagnostics())
                .extracting(Diagnostic::code)
                .as("and the drift diagnostic is gone — status() adds it from the flag, not from "
                        + "the generations, so a surviving flag would re-emit it here")
                .doesNotContain(ChainDiagnosticCodes.GENERATION_DRIFT);
        assertThat(repaired.graphGenerationId())
                .as("the companion field cleared too: status() reports the manifest generation "
                        + "again, never the drifted root's forced sentinel")
                .isNotEqualTo(DriftFixture.FORCED_GENERATION)
                .isEqualTo(repaired.artifactGenerationId());
    }

    @Test
    void theTwoRootsCarryDifferentGenerationsSoTheAlreadyLoadedArmIsProvablyBypassed() throws Exception {
        // The precondition that makes the fixture valid rather than lucky. If the two roots ever
        // shared a manifest generation, the second load would short-circuit on arm 7, the clear
        // would never run, and the test above would be asserting FRESH about a path that never
        // cleared anything — passing while proving nothing.
        IncompatibleIndexTestSupport.stageFreshIndex(driftedRoot);
        IncompatibleIndexTestSupport.stageFreshIndex(healthyRoot);

        RetrievalStatus a = IncompatibleIndexTestSupport.freshService(driftedRoot)
                .loadStoredIndex(driftedRoot);
        RetrievalStatus b = IncompatibleIndexTestSupport.freshService(healthyRoot)
                .loadStoredIndex(healthyRoot);

        assertThat(a.artifactGenerationId())
                .as("independently indexed roots must carry different minted generation ids")
                .isNotBlank()
                .isNotEqualTo(b.artifactGenerationId());
    }
}
