package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.RankedResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LuceneArtifactSearchRollingUpgradeTest {

    @TempDir
    Path tempDir;

    @Test
    void documentWithoutTestScopeFieldIsTreatedAsProductionAndScoredAtOne() throws IOException {
        // Build a pre-040 shape document on disk WITHOUT the testScope field.
        Path indexDir = tempDir.resolve("lucene").resolve("artifacts");
        java.nio.file.Files.createDirectories(indexDir);
        try (Directory directory = FSDirectory.open(indexDir);
                IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            Document document = new Document();
            document.add(new StringField(LuceneIndexSchema.ID, "java.class:com.example.Pre040", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.ID_NORMALIZED,
                    LuceneIndexSchema.normalize("java.class:com.example.Pre040"), Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.KIND, "java.class", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.MODULE, "orders", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.PRODUCER, "test-fixture", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.GENERATION_ID, "generation-039", Field.Store.YES));
            // sourceLocation suggests a test path but the testScope field is
            // ABSENT — pre-040 indexes never wrote testScope.
            document.add(new StringField(LuceneIndexSchema.SOURCE_LOCATION,
                    "module/src/test/java/com/example/Pre040.java", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.NAME, "Pre040", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.NAME_NORMALIZED, "pre040", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.QUALIFIED_NAME, "com.example.Pre040", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, "com.example.pre040", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.SUMMARY, "Pre-040 fixture", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.CONFIDENCE, "EXACT", Field.Store.YES));
            document.add(new StringField(LuceneIndexSchema.ARCHITECTURAL_ROLE, "", Field.Store.YES));
            // Note: no LuceneIndexSchema.TEST_SCOPE field added — simulates the
            // pre-040 schema.
            document.add(new TextField(LuceneIndexSchema.SEARCHABLE_TEXT, "Pre040 fixture", Field.Store.YES));
            writer.updateDocument(new Term(LuceneIndexSchema.ID_NORMALIZED,
                    LuceneIndexSchema.normalize("java.class:com.example.Pre040")), document);
            writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(TokenizationMode.DEFAULT, "generation-039").entrySet());
            writer.commit();
        }

        // Load the pre-040 index with the 040 searcher.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(tempDir);

        List<RankedResult> results = search.search("Pre040", null, null, DEFAULT_CONTROLS);

        // Without testScope, FR-014 says treat as "false" (no deranking) — the
        // production-shape score is preserved exactly.
        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.Pre040");
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.001));
    }

    @Test
    void postUpgradeReindexAppliesDerankingForTestScopeArtifacts() {
        // After re-indexing with the 040 binary, the same test-source artifact
        // is now correctly identified and scored with deranking applied.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Pre040", "java.class", "orders", "Pre040",
                        "com.example.Pre040", "Pre040 fixture",
                        "module/src/test/java/com/example/Pre040.java")),
                "generation-040");

        List<RankedResult> results = search.search("Pre040", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).score()).isCloseTo(0.7, within(0.001));
    }
}
