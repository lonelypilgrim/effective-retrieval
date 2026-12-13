package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LucenePersistentArtifactSearchTest {
    @TempDir
    Path tempDir;

    @Test
    void reloadsDurableIndexWithEquivalentSearchOrderingAndDisplayEvidenceFields() {
        // Post-040: renamed display names to "WorkflowCoordinator" / "DataAccessor"
        // so neither nameNormalized contains the query's leading token "order".
        // The multi-token probe excludes both candidates, BM25 ordering is
        // preserved, and the reload-equivalence assertion (this test's intent)
        // still holds on the BM25-tier scores.
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(
                artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                        "WorkflowCoordinator", "com.example.orders.WorkflowCoordinator",
                        "order service retry retry", "src/main/java/com/example/orders/OrderService.java:L12-L48"),
                artifact("spring.bean:orderRepository", "spring.bean", "orders",
                        "DataAccessor", "com.example.spring.DataAccessor",
                        "order repository bean", "src/main/resources/spring/orders.xml:L20-L24")));
        List<RankedResult> before = original.search("order service", null, null, DEFAULT_CONTROLS);

        original.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);
        List<RankedResult> after = reloaded.search("order service", null, null, DEFAULT_CONTROLS);

        assertThat(after).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.orders.OrderService",
                "spring.bean:orderRepository");
        assertThat(after).extracting(RankedResult::matchPhase).containsExactly(MatchPhase.BM25, MatchPhase.BM25);
        assertThat(after).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(after.get(0).score()).isCloseTo(before.get(0).score(), Offset.offset(0.0000001));
        assertThat(after.get(1).score()).isCloseTo(before.get(1).score(), Offset.offset(0.0000001));
        assertThat(after.getFirst().name()).isEqualTo("WorkflowCoordinator");
        assertThat(after.getFirst().qualifiedName()).isEqualTo("com.example.orders.WorkflowCoordinator");
        assertThat(after.getFirst().sourceLocation())
                .isEqualTo("src/main/java/com/example/orders/OrderService.java:L12-L48");
        assertThat(after.getFirst().evidenceAvailable()).isTrue();
        assertThat(after.getFirst().explanation()).isEqualTo("Query-local BM25 text match");
    }

    @Test
    void missingAndEmptyWorkspaceLoadAsUsableEmptyIndexes() throws Exception {
        Path missingWorkspace = tempDir.resolve("missing");
        Path emptyWorkspace = tempDir.resolve("empty");
        Files.createDirectories(emptyWorkspace);

        LuceneArtifactSearch missing = new LuceneArtifactSearch();
        LuceneArtifactSearch empty = new LuceneArtifactSearch();

        assertThatCode(() -> missing.load(missingWorkspace)).doesNotThrowAnyException();
        assertThatCode(() -> empty.load(emptyWorkspace)).doesNotThrowAnyException();
        assertThat(missing.search("OrderService", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(empty.search("OrderService", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    @Test
    void emptyIndexSaveLoadRemainsSearchableAndEmpty() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();

        original.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        assertThat(reloaded.search("OrderService", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    @Test
    void corruptWorkspaceAndOpenFailuresUseStablePathContainingExceptions() throws Exception {
        Path corruptWorkspace = tempDir.resolve("corrupt");
        Path indexFileInsteadOfDirectory = corruptWorkspace.resolve("lucene").resolve("artifacts");
        Files.createDirectories(indexFileInsteadOfDirectory.getParent());
        Files.writeString(indexFileInsteadOfDirectory, "not a directory", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new LuceneArtifactSearch().load(corruptWorkspace))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("Unable to load Lucene artifact index")
                .hasMessageContaining(corruptWorkspace.toString());

        Path unsavableWorkspace = tempDir.resolve("unsavable");
        Files.writeString(unsavableWorkspace, "not a directory", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> new LuceneArtifactSearch().save(unsavableWorkspace))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("Unable to save Lucene artifact index")
                .hasMessageContaining(unsavableWorkspace.toString());
    }

    @Test
    void unsupportedSchemaVersionFailsWithRebuildRequiredMessage() throws Exception {
        Path indexDirectory = tempDir.resolve("lucene").resolve("artifacts");
        Files.createDirectories(indexDirectory);
        try (FSDirectory directory = FSDirectory.open(indexDirectory);
                IndexWriter writer = new IndexWriter(directory,
                        new IndexWriterConfig().setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
            writer.addDocument(new Document());
            writer.setLiveCommitData(List.of(java.util.Map.entry(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, "999")));
            writer.commit();
        }

        assertThatThrownBy(() -> new LuceneArtifactSearch().load(tempDir))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("Unable to load Lucene artifact index")
                .hasMessageContaining("Unsupported Lucene artifact index schema/version: 999")
                .hasMessageContaining(tempDir.toString());
    }
}
