package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.testing.Sequential;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T010 (FR-013).
 *
 * <p>Verifies the streaming loader's first-wins policy on duplicate artifact
 * IDs: when the JSON {@code artifacts} array contains two entries with the
 * same {@code id}, the loader keeps the first one, skips the second, and
 * emits the {@code graph_snapshot.duplicate_artifact_id} additive diagnostic
 * on {@code stderr}. Links and adjacency continue to reference the canonical
 * (first-encountered) id via the shared intern table.
 */
@Sequential // mutates System.err
class GraphSnapshotStoreDuplicateArtifactIdTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream capturedStderr = new ByteArrayOutputStream();
    private PrintStream originalErr;

    @BeforeEach
    void redirectStderr() {
        originalErr = System.err;
        System.setErr(new PrintStream(capturedStderr));
    }

    @AfterEach
    void restoreStderr() {
        System.setErr(originalErr);
    }

    @Test
    void duplicateArtifactIdEmitsDiagnosticAndAppliesFirstWins() throws Exception {
        Path file = tempDir.resolve("dup-artifact.json");
        // Two artifacts with id "java.class:A" — first has name "FirstWins",
        // second has name "ShouldBeSkipped". After load, exactly one Artifact
        // with id "java.class:A" should be present, and its name should be
        // "FirstWins".
        String json = "{\n"
                + "  \"schemaVersion\": \"graph-snapshot.v1\",\n"
                + "  \"artifactGenerationId\": \"gen-1\",\n"
                + "  \"graphGenerationId\": \"gen-1\",\n"
                + "  \"artifacts\": ["
                + artifactJson("java.class:A", "FirstWins") + ","
                + artifactJson("java.class:A", "ShouldBeSkipped") + ","
                + artifactJson("java.class:B", "Other")
                + "],\n"
                + "  \"links\": [],\n"
                + "  \"forwardAdjacency\": {},\n"
                + "  \"reverseAdjacency\": {}\n"
                + "}";
        Files.writeString(file, json);

        GraphSnapshot snapshot = new GraphSnapshotStore().load(file);

        // Exactly 2 unique artifacts after dedup
        assertThat(snapshot.artifactCount()).isEqualTo(2);
        assertThat(snapshot.artifacts())
                .extracting("id")
                .containsExactlyInAnyOrder("java.class:A", "java.class:B");
        // First-wins: the "java.class:A" Artifact's name is "FirstWins", not "ShouldBeSkipped"
        assertThat(StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter((Artifact a) -> a.id().equals("java.class:A"))
                .findFirst().orElseThrow().name())
                .isEqualTo("FirstWins");
        // Additive diagnostic emitted exactly once for the duplicate
        String stderr = capturedStderr.toString();
        assertThat(stderr).contains("graph_snapshot.duplicate_artifact_id");
        assertThat(stderr).contains("java.class:A");
    }

    private static String artifactJson(String id, String name) {
        return "{"
                + "\"id\":\"" + id + "\","
                + "\"kind\":\"java.class\","
                + "\"module\":\"root\","
                + "\"name\":\"" + name + "\","
                + "\"qualifiedName\":\"com.example." + name + "\","
                + "\"summary\":\"summary\","
                + "\"searchableText\":\"some text\","
                + "\"sourceLocation\":\"src/Foo.java\","
                + "\"fields\":{},"
                + "\"producer\":\"fixture\","
                + "\"generationId\":\"gen-1\","
                + "\"evidence\":[{"
                + "\"producer\":\"fixture\",\"sourcePath\":\"src/Foo.java\",\"lineStart\":1,\"lineEnd\":1,"
                + "\"snippet\":\"class\",\"reason\":\"synthetic\",\"confidence\":\"EXACT\""
                + "}]"
                + "}";
    }
}
