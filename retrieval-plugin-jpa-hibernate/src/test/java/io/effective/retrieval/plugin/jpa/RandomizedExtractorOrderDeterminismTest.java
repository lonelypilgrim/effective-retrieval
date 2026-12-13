package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 122 T059 [US4]: within-extractor randomized-order determinism (FR-004, SC-004 determinism clause). The
 * SAME entity evidence set, with the WITHIN-extractor artifact order RANDOMIZED, resolves to the
 * IDENTICAL per-scope-key decision (band + decision id) every time. The store's conflict-aware
 * {@code resolve(...)} is commutative and the stamper's final-store stamping is order-independent, so a
 * promoted same-file-scope key always lands on {@code jpa-conflict} with sorted candidate bands
 * regardless of which entity wrote first.
 */
class RandomizedExtractorOrderDeterminismTest {

    private static final String AMBIGUOUS_FIXTURE = "src/test/resources/fixtures/ambiguous-same-file";

    @Test
    void withinExtractorOrderYieldsIdenticalPerScopeDecision() {
        // Real-extract the two same-file entities (javax LegacyPatient + jakarta ModernPatient) ONCE.
        List<Artifact> entities = realExtract();
        assertThat(entities).hasSize(2);

        Random random = new Random(9001L);
        Map<String, String> baseline = null;
        for (int iteration = 0; iteration < 40; iteration++) {
            List<Artifact> shuffled = new ArrayList<>(entities);
            Collections.shuffle(shuffled, random);
            Map<String, String> resolved = resolvePerScope(shuffled);
            if (baseline == null) {
                baseline = resolved;
            } else {
                assertThat(resolved)
                        .as("iteration %d order=%s", iteration,
                                shuffled.stream().map(Artifact::id).toList())
                        .isEqualTo(baseline);
            }
        }
        // The single shared file-scope key is promoted to the sorted-conflict band, deterministically.
        assertThat(baseline).hasSize(1);
        assertThat(baseline.values()).containsOnly("jpa-conflict|[jpa-jakarta, jpa-javax]");
    }

    /** Stamp the shuffled artifacts through a FRESH store; map each store key → "band|candidateBands". */
    private Map<String, String> resolvePerScope(List<Artifact> shuffled) {
        ProjectProfile profile = new ProjectProfile("jpa-122-rand", Paths.get(".").toAbsolutePath(),
                List.of(), List.of(), Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        context.setFrameworkSelectionStore(store);
        JpaVersionStamper.stamp(shuffled, context);
        Map<String, String> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, FrameworkSelection> entry : store.snapshot().entrySet()) {
            FrameworkSelection decision = entry.getValue();
            resolved.put(entry.getKey(), decision.versionBand() + "|" + decision.candidateBands());
        }
        return resolved;
    }

    private List<Artifact> realExtract() {
        Path project = Paths.get(AMBIGUOUS_FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-rand-extract", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(0);
        // Strip the stamp so each iteration re-resolves from the raw annotationType field.
        return extractor.extract(project, context).stream()
                .filter(a -> "jpa.entity".equals(a.kind()))
                .map(RandomizedExtractorOrderDeterminismTest::stripVersionFields)
                .toList();
    }

    private static Artifact stripVersionFields(Artifact artifact) {
        Map<String, Object> fields = new LinkedHashMap<>(artifact.fields());
        fields.remove("versionBand");
        fields.remove("versionConfidence");
        fields.remove("frameworkDecisionId");
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                artifact.sourceLocation(), Map.copyOf(fields), artifact.producer(), artifact.generationId(),
                artifact.evidence());
    }
}
