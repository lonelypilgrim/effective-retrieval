package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 327 FR-009a — observers for the two seam operations that the stub-RED sweep proved had
 * <b>none</b>.
 *
 * <h2>Why this file exists</h2>
 *
 * FR-009a requires every operation on {@code ImpactReadModel.ServiceCallbacks} to have a test that
 * fails when that operation is stubbed to a constant, and it forbids taking a plausible-looking test
 * name as proof. Running that sweep over all twelve operations found ten discharged and <b>two not</b>. This class guards the first; the second is guarded by
 * {@link ImpactArtifactByIdFallbackGuardTest}:
 *
 * <ul>
 *   <li><b>{@code impactFreshness}</b> stubbed to always {@code CURRENT} left {@code ImpactAnalysisTest}
 *       green. Impact has three stale arms and all three emit the SAME diagnostic code,
 *       {@code retrieval.stale_generation}: the manifest-freshness arm, the {@code snapshotIsStale}
 *       arm, and the load-failure catch. The pre-existing test asserts only the code, so the
 *       {@code snapshotIsStale} arm covered for the stubbed one.</li>
 *   <li><b>{@code artifactById}</b> stubbed to {@code Optional.empty()} left the golden envelopes
 *       green. Reaching its fallback needs a snapshot that resolves adjacency but not identity —
 *       a state {@code InMemoryGraphSnapshot} cannot build, but a delegating double can. See
 *       {@link ImpactArtifactByIdFallbackGuardTest}.</li>
 * </ul>
 *
 * The test below therefore reaches a branch no existing test reaches. It is the difference
 * between "twelve operations have named observers" and "twelve operations have observers that
 * demonstrably fail when the operation is neutered".
 */
class ImpactSeamObserverGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void theManifestFreshnessArmIsObservableOnItsOwn() {
        // Manifest at a different generation than Lucene => status().freshness() is STALE, so
        // impactFreshness maps to STALE. The snapshot matches Lucene, so snapshotIsStale is FALSE and
        // the second arm cannot fire — isolating the operation under test.
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair()
                .indexWithManifestGeneration(projectRoot, "generation-2");

        ImpactResult result = service.impact(ImpactGuardFixture.ORIGIN_ID);

        assertThat(result.freshnessState())
                .as("the manifest-derived freshness alone must drive the result state; if this reads "
                        + "CURRENT, impactFreshness was stubbed or bypassed")
                .isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.diagnostics()).extracting(Diagnostic::message)
                .as("the MESSAGE is what separates the three stale arms — the code is identical on "
                        + "all of them, which is why a code-only assertion cannot observe this one")
                .contains("Lucene and graph generations differ.")
                .doesNotContain("Lucene and loaded graph snapshot generations differ.");
    }

}
