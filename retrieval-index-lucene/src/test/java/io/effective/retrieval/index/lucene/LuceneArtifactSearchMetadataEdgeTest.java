package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

class LuceneArtifactSearchMetadataEdgeTest {
    @Test
    void getByIdReturnsEmptyForBlankUnknownAndUnindexedIds() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        assertThat(search.getById(null)).isEmpty();
        assertThat(search.getById(" ")).isEmpty();
        assertThat(search.getById("java.class:missing")).isEmpty();

        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "order service",
                "src/main/java/OrderService.java:L1-L8")), "generation-007");

        assertThat(search.getById("java.class:missing")).isEmpty();
    }

    @Test
    void explicitGenerationIndexReplacesDocumentsFromEarlierGeneration() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact legacy = artifact("java.class:com.example.LegacyOrderService", "java.class", "orders",
                "LegacyOrderService", "com.example.LegacyOrderService", "legacyobsolete",
                "src/main/java/LegacyOrderService.java:L1-L8");
        Artifact current = artifact("java.class:com.example.CurrentOrderService", "java.class", "orders",
                "CurrentOrderService", "com.example.CurrentOrderService", "currentfresh",
                "src/main/java/CurrentOrderService.java:L1-L8");

        search.index(List.of(legacy), "generation-old");
        search.index(List.of(current), "generation-new");

        assertThat(search.currentGenerationId()).contains("generation-new");
        assertThat(search.getById(legacy.id())).isEmpty();
        assertThat(search.search("legacyobsolete", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("currentfresh", null, null, DEFAULT_CONTROLS))
                .extracting(result -> result.artifactId() + "#" + result.rank())
                .containsExactly("java.class:com.example.CurrentOrderService#1");
    }

    @Test
    void legacyAppendIndexPreservesExistingUpdateSemanticsAndGenerationFromArtifact() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact first = artifact("java.class:com.example.First", "java.class", "orders",
                "First", "com.example.First", "shared text first", "src/main/java/First.java:L1-L8");
        Artifact second = artifact("java.class:com.example.Second", "java.class", "orders",
                "Second", "com.example.Second", "shared text second", "src/main/java/Second.java:L1-L8");

        search.index(List.of(first));
        search.index(List.of(second));

        assertThat(search.currentGenerationId()).contains("generation-006");
        assertThat(search.getById(first.id()).orElseThrow().name()).isEqualTo("First");
        assertThat(search.getById(second.id()).orElseThrow().name()).isEqualTo("Second");
        assertThat(search.search("shared", null, null, DEFAULT_CONTROLS)).extracting(result -> result.artifactId())
                .containsExactly("java.class:com.example.First", "java.class:com.example.Second");
    }

    @Test
    void explicitEmptyGenerationClearsDocumentsButKeepsGenerationMetadata() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.Legacy", "java.class", "orders",
                "Legacy", "com.example.Legacy", "legacy-token", "src/main/java/Legacy.java:L1-L8")),
                "generation-old");

        search.index(List.of(), "generation-empty");

        assertThat(search.currentGenerationId()).contains("generation-empty");
        assertThat(search.search("legacy-token", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.getById("java.class:com.example.Legacy")).isEmpty();
    }
}
