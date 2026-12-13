package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 122 negative control for {@link SameFileAmbiguousTest} (FR-003a): two entity declarations in ONE
 * file on the SAME {@code jakarta.persistence} namespace. Both extractor writes hit the same
 * {@code :file:<relpath>} key with the IDENTICAL band, so the conflict-aware store write is IDEMPOTENT —
 * NO promotion to {@code CONFLICT}, NO {@code framework_version_ambiguous} (COUNT==0) — and both
 * artifacts are stamped {@code jpa-jakarta}. This proves same-file disagreement (not mere co-location)
 * is what triggers ambiguous.
 */
class IdenticalBandSameFileTest {

    private static final String FIXTURE = "src/test/resources/fixtures/identical-band-same-file";
    private static final String FILE_DECISION_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/TwoJakartaEntities.java";

    @Test
    void twoJakartaEntitiesInOneFileRaiseNoAmbiguousAndBothStampJakarta() {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-identical-same-file", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        context.setFrameworkSelectionStore(store);
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(0);

        List<Artifact> artifacts = extractor.extract(project, context);

        // No ambiguous diagnostic at all (COUNT==0) — the second write was idempotent, not a conflict.
        long ambiguous = context.diagnostics().stream()
                .filter(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS.equals(d.code()))
                .count();
        assertThat(ambiguous).isEqualTo(0);

        // The shared file-scope key stayed decided (NONE), not promoted to CONFLICT.
        FrameworkSelection decision = store.get(FILE_DECISION_ID).orElseThrow();
        assertThat(decision.conflictState()).isEqualTo(ConflictState.NONE);
        assertThat(decision.versionBand()).isEqualTo("jpa-jakarta");
        assertThat(decision.candidateBands()).isEmpty();

        // Both entity artifacts in that file carry the decided jakarta band (not jpa-conflict).
        List<Artifact> entities = artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).toList();
        assertThat(entities).hasSize(2);
        assertThat(entities).allSatisfy(e -> {
            assertThat(e.fields()).containsEntry("versionBand", "jpa-jakarta");
            assertThat(e.fields()).containsEntry("versionConfidence", "INFERRED");
        });
    }
}
