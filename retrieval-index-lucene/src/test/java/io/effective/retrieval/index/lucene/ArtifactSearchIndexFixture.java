package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.store.FSDirectory;

/**
 * Feature 369 — writes a minimal, generation-stamped Lucene index from a list of artifacts, so a
 * fixture index can be produced from outside this package (where {@link ArtifactSearchDocument} and
 * {@link LuceneIndexSchema} are not visible). Test scope only.
 */
public final class ArtifactSearchIndexFixture {

    private ArtifactSearchIndexFixture() {
    }

    public static void write(Path directory, String generationId, List<Artifact> artifacts)
            throws IOException {
        try (FSDirectory fsDirectory = FSDirectory.open(directory);
                IndexWriter writer = new IndexWriter(fsDirectory, new IndexWriterConfig())) {
            for (Artifact artifact : artifacts) {
                writer.addDocument(ArtifactSearchDocument.fromArtifact(
                        artifact, generationId, Map.of(), d -> { }));
            }
            writer.setLiveCommitData(
                    Map.of(LuceneIndexSchema.COMMIT_GENERATION_ID, generationId).entrySet());
            writer.commit();
        }
    }

    /** Write real searchable facts with a large stored payload split across small codec segments. */
    public static void writeWithStoredPayload(Path directory, String generationId,
            List<Artifact> artifacts, int bytesPerArtifact) throws IOException {
        Random random = new Random(406);
        IndexWriterConfig config = new IndexWriterConfig()
                .setMergePolicy(NoMergePolicy.INSTANCE)
                .setMaxBufferedDocs(8)
                .setRAMBufferSizeMB(IndexWriterConfig.DISABLE_AUTO_FLUSH);
        try (FSDirectory fsDirectory = FSDirectory.open(directory);
                IndexWriter writer = new IndexWriter(fsDirectory, config)) {
            for (Artifact artifact : artifacts) {
                byte[] payload = new byte[bytesPerArtifact];
                random.nextBytes(payload);
                var document = ArtifactSearchDocument.fromArtifact(artifact, generationId);
                document.add(new StoredField("snapshot-fixture-payload", payload));
                writer.addDocument(document);
            }
            writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(TokenizationMode.DEFAULT, generationId).entrySet());
            writer.commit();
        }
    }
}
