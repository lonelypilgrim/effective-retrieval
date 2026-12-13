package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T036) — edge cases: nonsense prompt (SC-008 low-signal, no false positives), unknown seed
 * (diagnostic not crash), stale-generation consistency, seeds-only whitespace prompt.
 */
class RelatedContextEdgeCasesTest {

    @Test
    void nonsensePromptReturnsLowSignalWithNoConfidentFalsePositives(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("zzqqxv nonexistent gibberish token").build());
        // empty or near-empty; honest low-signal diagnostic; no fabricated primary-band resources.
        assertThat(r.diagnostics().stream().anyMatch(d -> d.code().contains("low_signal"))
                || r.rankedResources().isEmpty()).isTrue();
    }

    @Test
    void unknownSeedProducesADiagnosticNotACrash(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo")
                        .seedArtifactIds(java.util.List.of("java.method:does.not.Exist#nope()")).build());
        assertThat(r.diagnostics().stream().anyMatch(d -> d.code().equals("related.unknown_seed"))).isTrue();
    }

    @Test
    void responseCarriesAConsistentGenerationAndFreshness(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo").build());
        assertThat(r.generationId()).isNotBlank();
        assertThat(r.snapshotId()).startsWith("index:");
        assertThat(r.freshness()).isNotBlank();
    }

    @Test
    void seedsOnlyWhitespacePromptExpandsFromSeeds(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        String methodId = loaded.constants().fooLoadFoo();
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder(" .")
                        .seedArtifactIds(java.util.List.of(methodId)).build());
        assertThat(r.rankedResources()).isNotEmpty();
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(methodId);
    }
}
