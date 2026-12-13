package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T008 (FR-004, SC-005).
 *
 * <p>Verifies that {@link Artifact} instances obtained via
 * {@link GraphSnapshot#artifacts()} after a streaming load carry the empty
 * string for {@code searchableText}, regardless of what the JSON payload
 * contained. Lucene remains the authoritative source for full searchable
 * text; the graph snapshot only carries identity and traversal metadata.
 */
class GraphSnapshotStoreSearchableTextOmittedTest {

    @TempDir
    Path tempDir;

    @Test
    void loadedArtifactsCarryEmptySearchableTextRegardlessOfWireValue() throws Exception {
        // Build a snapshot whose artifacts have non-empty searchableText, then
        // save + reload and verify the loaded artifacts' searchableText is "".
        Artifact populated = new Artifact(
                "java.class:Populated", "java.class", "root", "Populated", "com.example.Populated",
                "Has lots of text", "this is a long searchableText payload that should be dropped",
                "src/Populated.java", Map.of(), "fixture", "gen-1",
                List.of(new Evidence("fixture", "src/Populated.java", 1, 1,
                        "class Populated", "synthetic", Confidence.EXACT)));
        GraphSnapshot original = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(populated), List.of());

        // Post-054, build() also drops searchableText in memory (FR-004). Verify
        // that the built snapshot already returns "" for searchableText.
        assertThat(original.artifacts().iterator().next().searchableText()).isEmpty();

        Path file = tempDir.resolve("populated.json");
        new GraphSnapshotStore().save(file, original);

        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        assertThat(loaded.artifactCount()).isEqualTo(1);
        Artifact loadedArtifact = loaded.artifacts().iterator().next();
        assertThat(loadedArtifact.id()).isEqualTo("java.class:Populated");
        assertThat(loadedArtifact.searchableText()).isEmpty();
    }
}
