package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LuceneArtifactRolePersistenceTest {
    @TempDir
    Path tempDir;

    @Test
    void storesIndexesAndReconstructsArchitecturalRoleAsKeywordField() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact artifact = artifact("spring.bean:orderService", "spring.bean", "role.service");

        search.index(List.of(artifact), "generation-role");
        search.save(tempDir);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(tempDir);

        assertThat(loaded.getById("spring.bean:orderservice").orElseThrow().fields())
                .containsExactly(Map.entry(ArchitecturalRole.FIELD, "role.service"));
        assertThat(ArtifactSearchDocument.fromArtifact(artifact).get(LuceneIndexSchema.ARCHITECTURAL_ROLE))
                .isEqualTo("role.service");
    }

    @Test
    void reconstructsNoRoleFieldForLegacyArtifactsWithoutArchitecturalRole() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence evidence = new Evidence("test-fixture", "src/Legacy.java", 1, 1,
                "Legacy", "legacy fixture", Confidence.EXACT);
        Artifact legacyArtifact = new Artifact("java.class:Legacy", "java.class", "legacy",
                "Legacy", "java.class:Legacy", "summary", "Legacy", "src/Legacy.java",
                Map.of("otherMetadata", "not serialized"), "test-fixture", "gen-1", List.of(evidence));

        search.index(List.of(legacyArtifact), "generation-role");
        search.save(tempDir);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(tempDir);

        assertThat(loaded.getById("java.class:legacy").orElseThrow().fields()).isEmpty();
        assertThat(ArtifactSearchDocument.fromArtifact(legacyArtifact).get(LuceneIndexSchema.ARCHITECTURAL_ROLE))
                .isEmpty();
    }

    private Artifact artifact(String id, String kind, String role) {
        Evidence evidence = new Evidence("test-fixture", "src/Order.java", 1, 2, id, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary",
                id, "src/Order.java", Map.of(
                ArchitecturalRole.FIELD, role,
                "role", "plugin-local",
                "otherMetadata", "not serialized to lucene"), "test-fixture", "gen-1",
                List.of(evidence));
    }
}
