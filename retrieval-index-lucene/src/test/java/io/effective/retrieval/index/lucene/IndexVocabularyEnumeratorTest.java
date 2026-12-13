package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 369 (T013) — the enumerator's three load-bearing properties, each shown in BOTH directions:
 * the memo returns the identical object, a second different directory <em>throws</em>, and a
 * generation other than the expected one is <em>refused</em>.
 */
class IndexVocabularyEnumeratorTest {

    private static Artifact type(String simpleName, String generation) {
        Evidence evidence = new Evidence("java-source", simpleName + ".java", 1, 2, simpleName,
                "t", Confidence.EXACT);
        return new Artifact("java.class:org.openmrs." + simpleName, "java.class", "root",
                simpleName, "org.openmrs." + simpleName, "summary", "text",
                simpleName + ".java:L1", Map.of(), "java-source", generation, List.of(evidence));
    }

    private static void writeIndex(Path directory, String generation, String... simpleNames)
            throws IOException {
        try (FSDirectory fsDirectory = FSDirectory.open(directory);
                IndexWriter writer = new IndexWriter(fsDirectory, new IndexWriterConfig())) {
            for (String simpleName : simpleNames) {
                writer.addDocument(ArtifactSearchDocument.fromArtifact(
                        type(simpleName, generation), generation, Map.of(), d -> { }));
            }
            writer.setLiveCommitData(
                    Map.of(LuceneIndexSchema.COMMIT_GENERATION_ID, generation).entrySet());
            writer.commit();
        }
    }

    @BeforeEach
    @AfterEach
    void forgetTheJvmMemo() {
        IndexVocabularyEnumerator.resetForTest();
    }

    @Test
    void openOnceReturnsTheIdenticalObjectOnASecondCall(@TempDir Path tmp) throws IOException {
        Path index = tmp.resolve("served");
        writeIndex(index, "gen-A", "PatientService", "OrderService");

        IndexVocabularyEnumerator first = IndexVocabularyEnumerator.openOnce(index);
        IndexVocabularyEnumerator second = IndexVocabularyEnumerator.openOnce(index);

        assertThat(second).isSameAs(first);
        assertThat(first.generationId()).isEqualTo("gen-A");
        assertThat(first.size()).isEqualTo(2);
        assertThat(first.artifacts()).extracting(Artifact::name)
                .containsExactlyInAnyOrder("PatientService", "OrderService");
    }

    @Test
    void aSecondDIFFERENTDirectoryThrowsRatherThanSilentlyReturningTheFirst(@TempDir Path tmp)
            throws IOException {
        Path first = tmp.resolve("served");
        Path second = tmp.resolve("other");
        writeIndex(first, "gen-A", "PatientService");
        writeIndex(second, "gen-B", "OrderService");

        IndexVocabularyEnumerator.openOnce(first);

        assertThatThrownBy(() -> IndexVocabularyEnumerator.openOnce(second))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("vocabulary-directory-conflict");
    }

    @Test
    void aGenerationOtherThanTheExpectedOneIsRefusedAndNamesBoth(@TempDir Path tmp)
            throws IOException {
        Path index = tmp.resolve("served");
        writeIndex(index, "gen-A", "PatientService");

        IndexVocabularyEnumerator vocabulary = IndexVocabularyEnumerator.openOnce(index);

        assertThat(vocabulary.requireGeneration("gen-A")).isSameAs(vocabulary);
        assertThatThrownBy(() -> vocabulary.requireGeneration("gen-REPUBLISHED"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("generation-split")
                .hasMessageContaining("gen-A")
                .hasMessageContaining("gen-REPUBLISHED");
    }

    @Test
    void anIndexWithNoGenerationStampIsRefusedRatherThanEnumeratedUnscoped(@TempDir Path tmp)
            throws IOException {
        Path index = tmp.resolve("unstamped");
        try (FSDirectory fsDirectory = FSDirectory.open(index);
                IndexWriter writer = new IndexWriter(fsDirectory, new IndexWriterConfig())) {
            writer.addDocument(ArtifactSearchDocument.fromArtifact(
                    type("PatientService", "gen-A"), "gen-A", Map.of(), d -> { }));
            writer.commit();
        }

        assertThatThrownBy(() -> IndexVocabularyEnumerator.openOnce(index))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("generation-absent");
    }
}
