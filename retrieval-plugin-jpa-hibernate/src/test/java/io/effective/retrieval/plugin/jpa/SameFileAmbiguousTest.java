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
 * 122 T051 [US2]: same-file ambiguous (FR-003a, Edge Case). The {@code ambiguous-same-file/} fixture
 * holds two entity declarations in ONE file — one on {@code javax.persistence}, one on
 * {@code jakarta.persistence} — so the two extractor writes hit the SAME {@code :file:<relpath>} key
 * with differing bands. The conflict-aware store write promotes the key to
 * {@code conflictState=CONFLICT} with {@code versionBand=jpa-conflict} (sorted candidate bands) and the
 * stamper emits exactly ONE budgeted {@code jpa-hibernate.framework_version_ambiguous} WARN.
 */
class SameFileAmbiguousTest {

    private static final String FIXTURE = "src/test/resources/fixtures/ambiguous-same-file";
    private static final String RELPATH = "src/main/java/com/acme/MixedEntities.java";
    private static final String FILE_DECISION_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:file:" + RELPATH;

    @Test
    void sameFileDisagreementRaisesExactlyOneAmbiguousAndPromotesTheKey() {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-ambiguous-it", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        context.setFrameworkSelectionStore(store);
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(0);
        List<Artifact> artifacts = extractor.extract(project, context);

        // Exactly ONE ambiguous WARN (the promoting write), COUNT==1.
        long ambiguous = context.diagnostics().stream()
                .filter(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS.equals(d.code()))
                .count();
        assertThat(ambiguous).isEqualTo(1);

        // The store key is promoted to CONFLICT with the jpa-conflict sentinel + SORTED candidate bands.
        FrameworkSelection decision = store.get(FILE_DECISION_ID).orElseThrow();
        assertThat(decision.conflictState()).isEqualTo(ConflictState.CONFLICT);
        assertThat(decision.versionBand()).isEqualTo("jpa-conflict");
        // Sorted lexicographically: "jpa-jakarta" < "jpa-javax".
        assertThat(decision.candidateBands()).containsExactly("jpa-jakarta", "jpa-javax");

        // Both entity artifacts in that file reflect the promoted conflict band (final-store stamping).
        List<Artifact> entities = artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).toList();
        assertThat(entities).hasSize(2);
        assertThat(entities).allSatisfy(e ->
                assertThat(e.fields()).containsEntry("versionBand", "jpa-conflict"));
    }
}
