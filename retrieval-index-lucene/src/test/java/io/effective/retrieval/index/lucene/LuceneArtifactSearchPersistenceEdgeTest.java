package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LuceneArtifactSearchPersistenceEdgeTest {
    @TempDir
    Path tempDir;

    @Test
    void savingTwiceOverwritesPreviouslyPersistedStaleDocuments() {
        LuceneArtifactSearch first = new LuceneArtifactSearch();
        first.index(List.of(artifact("java.class:com.example.LegacyOrderService", "java.class", "orders",
                "LegacyOrderService", "com.example.LegacyOrderService",
                "legacyonly", "src/main/java/LegacyOrderService.java:L1-L9")));
        first.save(tempDir);

        LuceneArtifactSearch replacement = new LuceneArtifactSearch();
        replacement.index(List.of(artifact("java.class:com.example.NewOrderService", "java.class", "orders",
                "NewOrderService", "com.example.NewOrderService",
                "freshonly", "src/main/java/NewOrderService.java:L1-L9")));
        replacement.save(tempDir);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        assertThat(reloaded.search("legacyonly", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(reloaded.search("freshonly", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.NewOrderService");
    }

    @Test
    void saveClearsExistingLuceneArtifactDirectoryBeforeWritingReplacement() throws Exception {
        Path artifactIndex = tempDir.resolve("lucene").resolve("artifacts");
        Path nestedStaleDirectory = artifactIndex.resolve("stale-directory");
        Files.createDirectories(nestedStaleDirectory);
        Path staleFile = artifactIndex.resolve("stale.marker");
        Path nestedStaleFile = nestedStaleDirectory.resolve("stale.marker");
        Files.writeString(staleFile, "old cache");
        Files.writeString(nestedStaleFile, "old nested cache");

        LuceneArtifactSearch replacement = new LuceneArtifactSearch();
        replacement.index(List.of(artifact("java.class:com.example.NewOrderService", "java.class", "orders",
                "NewOrderService", "com.example.NewOrderService",
                "freshonly", "src/main/java/NewOrderService.java:L1-L9")));

        replacement.save(tempDir);

        assertThat(staleFile).doesNotExist();
        assertThat(nestedStaleDirectory).doesNotExist();
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);
        assertThat(reloaded.search("freshonly", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.NewOrderService");
    }

    @Test
    void loadedIndexCanAcceptAdditionalArtifactsWithoutLosingPersistedOnes() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service", "src/main/java/OrderService.java:L1-L9")));
        original.save(tempDir);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(tempDir);
        loaded.index(List.of(artifact("spring.bean:orderService", "spring.bean", "orders",
                "orderService", "com.example.spring.orderService",
                "spring order service", "src/main/resources/spring/orders.xml:L4-L8")));

        assertThat(loaded.search("orderservice", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService", "spring.bean:orderService");
    }

    @Test
    void saveLoadPreservesArtifactsWithoutQualifiedNameOrSourceLocation() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(artifact("spring.bean:anonymousOrderBean", "spring.bean", "orders",
                "anonymousOrderBean", null,
                "anonymous order bean", null)));
        original.save(tempDir);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);
        RankedResult result = reloaded.search("spring.bean:anonymousorderbean", null, null, DEFAULT_CONTROLS)
                .getFirst();

        assertThat(result.artifactId()).isEqualTo("spring.bean:anonymousOrderBean");
        assertThat(result.name()).isEqualTo("anonymousOrderBean");
        assertThat(result.qualifiedName()).isEqualTo("");
        assertThat(result.sourceLocation()).isEqualTo("");
        assertThat(result.evidenceAvailable()).isFalse();
    }

    @Test
    void persistedSharedIndexKeepsKindAndModuleFiltersAfterReload() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(
                artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                        "OrderService", "com.example.orders.OrderService",
                        "order service", "src/main/java/orders/OrderService.java:L1-L9"),
                artifact("java.class:com.example.billing.OrderService", "java.class", "billing",
                        "OrderService", "com.example.billing.OrderService",
                        "order service", "src/main/java/billing/OrderService.java:L1-L9"),
                artifact("sql.table:orders", "sql.table", "database",
                        "ORDERS", "public.ORDERS",
                        "order service table", "db/schema/orders.sql:L1-L9")));
        original.save(tempDir);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        assertThat(reloaded.search("orderservice", "java.class", "orders", DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.orders.OrderService");
        assertThat(reloaded.search("order", "sql.table", "database", DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("sql.table:orders");
    }

    @Test
    void saveCreatesNativeLuceneArtifactDirectoryWithoutLegacyJsonState() throws Exception {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service", "src/main/java/OrderService.java:L1-L9")));

        original.save(tempDir);

        Path artifactIndex = tempDir.resolve("lucene").resolve("artifacts");
        assertThat(Files.isDirectory(artifactIndex)).isTrue();
        try (var files = Files.list(artifactIndex)) {
            assertThat(files.anyMatch(path -> path.getFileName().toString().startsWith("segments"))).isTrue();
        }
        assertThat(Files.exists(tempDir.resolve("artifacts.json"))).isFalse();
    }

    @Test
    void indexWithMissingSchemaMetadataFailsAsUnsupportedAndMentionsWorkspace() throws Exception {
        Path indexDirectory = tempDir.resolve("lucene").resolve("artifacts");
        Files.createDirectories(indexDirectory);
        try (FSDirectory directory = FSDirectory.open(indexDirectory);
                IndexWriter writer = new IndexWriter(directory,
                        new IndexWriterConfig().setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
            Document document = new Document();
            document.add(new StringField(LuceneIndexSchema.ID, "java.class:missing.Schema", Field.Store.YES));
            writer.addDocument(document);
            writer.commit();
        }

        assertThatThrownBy(() -> new LuceneArtifactSearch().load(tempDir))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("Unsupported Lucene artifact index schema/version: null")
                .hasMessageContaining(tempDir.toString());
    }

    @Test
    void persistedExactProbeAndBm25ResultsKeepTheirPhaseSpecificExplanations() {
        // Post-040: renamed billing artifact's display name to "Archive" so
        // nameNormalized "archive" does not contain "invoice" — the multi-
        // token probe excludes it and the BM25 explanation is preserved.
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService",
                        "coordinated workflow", "src/main/java/OrderService.java:L1-L9"),
                artifact("java.class:com.example.InvoiceArchive", "java.class", "billing",
                        "Archive", "com.example.Archive",
                        "invoice archive storage", "src/main/java/InvoiceArchive.java:L1-L9")));
        original.save(tempDir);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        RankedResult exact = reloaded.search("java.class:com.example.orderservice", null, null, DEFAULT_CONTROLS)
                .getFirst();
        RankedResult probe = reloaded.search("orderservice", null, null, DEFAULT_CONTROLS).getFirst();
        RankedResult bm25 = reloaded.search("invoice archive", null, null, DEFAULT_CONTROLS).getFirst();

        assertThat(exact.matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(exact.explanation()).isEqualTo("Exact artifact ID match");
        assertThat(probe.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(probe.explanation()).isEqualTo("Deterministic identifier probe matched");
        assertThat(bm25.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(bm25.explanation()).isEqualTo("Query-local BM25 text match");
    }

    @Test
    void loadingMissingWorkspaceAfterUsingIndexReplacesOldSearchStateWithEmptyState() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service", "src/main/java/OrderService.java:L1-L9")));

        search.load(tempDir.resolve("does-not-exist"));

        assertThat(search.search("orderservice", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    @Test
    void loadingEmptyWorkspaceAfterUsingIndexReplacesOldSearchStateWithEmptyState() throws Exception {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.InvoiceService", "java.class", "billing",
                "InvoiceService", "com.example.InvoiceService",
                "invoice service", "src/main/java/InvoiceService.java:L1-L9")));
        Path emptyWorkspace = tempDir.resolve("empty-workspace");
        Files.createDirectories(emptyWorkspace.resolve("lucene").resolve("artifacts"));

        search.load(emptyWorkspace);

        assertThat(search.search("invoiceservice", null, null, DEFAULT_CONTROLS)).isEmpty();
    }
}
