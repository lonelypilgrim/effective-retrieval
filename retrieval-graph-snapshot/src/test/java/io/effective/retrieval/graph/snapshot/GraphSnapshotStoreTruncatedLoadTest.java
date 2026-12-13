package io.effective.retrieval.graph.snapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 054 task T011 (SC-011 / FR-008b).
 *
 * <p>Verifies that {@link GraphSnapshotStore#load} surfaces a deterministic
 * {@link GraphSnapshotLoadException} when the input JSON is truncated or
 * malformed, rather than emitting a partially-constructed
 * {@link io.effective.retrieval.core.api.model.GraphSnapshot} that callers
 * might mistakenly use.
 *
 * <p>Pre-T016 (legacy {@code ObjectMapper.readValue} path): truncated input
 * raises a generic Jackson {@code JsonEOFException} subclass of
 * {@code IOException}. T016's streaming loader is required to convert any
 * Jackson parse failure into a {@code GraphSnapshotLoadException} so callers
 * have a single deterministic exception type to catch.
 */
class GraphSnapshotStoreTruncatedLoadTest {

    @TempDir
    Path tempDir;

    @Test
    void truncatedJsonRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("truncated.json");
        // Valid prefix that abruptly ends mid-`links` array.
        String truncated = "{\n"
                + "  \"schemaVersion\": \"graph-snapshot.v1\",\n"
                + "  \"artifactGenerationId\": \"gen-1\",\n"
                + "  \"graphGenerationId\": \"gen-1\",\n"
                + "  \"artifacts\": [],\n"
                + "  \"links\": [{\"id\":\"l1\",\"sourceId\":\"a:x\",\"targetId\":\"a:y\",\"type\":\"calls\",";
        Files.writeString(file, truncated);

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class)
                .hasMessageContaining(file.getFileName().toString());
    }

    @Test
    void malformedJsonAtTopLevelRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("malformed.json");
        Files.writeString(file, "not-a-json-object-at-all-just-bytes");

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    @Test
    void wrongSchemaVersionRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("wrong-schema.json");
        String wrongSchema = "{\n"
                + "  \"schemaVersion\": \"graph-snapshot.v2\",\n"
                + "  \"artifactGenerationId\": \"gen-1\",\n"
                + "  \"graphGenerationId\": \"gen-1\",\n"
                + "  \"artifacts\": [],\n"
                + "  \"links\": [],\n"
                + "  \"forwardAdjacency\": {},\n"
                + "  \"reverseAdjacency\": {}\n"
                + "}";
        Files.writeString(file, wrongSchema);

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class)
                .hasMessageContaining("graph-snapshot.v1");
    }
}
