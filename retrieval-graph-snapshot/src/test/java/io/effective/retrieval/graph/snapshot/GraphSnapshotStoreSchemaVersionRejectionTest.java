package io.effective.retrieval.graph.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 055 T025 (FR-018 / T025): schema-version rejection moved to the
 * load path. Replaces {@code SchemaCompatibilityTest.graphSnapshotRejectsUnknownMajorVersion}
 * which was removed from {@code retrieval-core-api} because the record constructor
 * no longer exists.
 *
 * <p>The valid JSON shape in each fixture includes all required top-level fields
 * ({@code schemaVersion}, {@code artifactGenerationId}, {@code graphGenerationId},
 * {@code artifacts}, {@code links}) so the parser fails specifically on the
 * schema-version check rather than on a missing-field parse error.
 */
class GraphSnapshotStoreSchemaVersionRejectionTest {

    @TempDir
    Path tempDir;

    @Test
    void loadRejectsUnknownMajorVersionV2() throws IOException {
        Path file = writeJson("""
                {"schemaVersion":"graph-snapshot.v2","artifactGenerationId":"a1","graphGenerationId":"g1",\
                "artifacts":[],"links":[]}""");

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class)
                .hasMessageContaining("graph-snapshot.v2");
    }

    @Test
    void loadRejectsUnknownMajorVersionV99() throws IOException {
        Path file = writeJson("""
                {"schemaVersion":"graph-snapshot.v99","artifactGenerationId":"a1","graphGenerationId":"g1",\
                "artifacts":[],"links":[]}""");

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class)
                .hasMessageContaining("graph-snapshot.v99");
    }

    @Test
    void loadRejectsMissingSchemaVersion() throws IOException {
        Path file = writeJson("""
                {"artifactGenerationId":"a1","graphGenerationId":"g1","artifacts":[],"links":[]}""");

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    @Test
    void loadRejectsEmptySchemaVersion() throws IOException {
        Path file = writeJson("""
                {"schemaVersion":"","artifactGenerationId":"a1","graphGenerationId":"g1",\
                "artifacts":[],"links":[]}""");

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    private Path writeJson(String json) throws IOException {
        Path file = tempDir.resolve("rejection-test-" + System.nanoTime() + ".json");
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }
}
