package io.effective.retrieval.graph.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class GraphGenerationHeaderTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"graph.json", "graph.json.gz"})
    void readsBothIndependentGenerationStampsFromTheWriterFormat(String name) {
        var store = new GraphSnapshotStore();
        Path file = root.resolve(name);
        store.save(file, store.build("artifacts-2", "graph-1", List.of(), List.of()));

        assertThat(GraphSnapshotStore.peekGenerations(file))
                .contains(new GraphSnapshotStore.Generations("artifacts-2", "graph-1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "{", "{\"schemaVersion\":\"unknown\",\"artifactGenerationId\":\"g\",\"graphGenerationId\":\"g\"}",
            "{\"schemaVersion\":\"graph-snapshot.v1\",\"artifactGenerationId\":3,\"graphGenerationId\":\"g\"}",
            "{\"schemaVersion\":\"graph-snapshot.v1\",\"artifactGenerationId\":\"g\"}",
            "{\"schemaVersion\":\"graph-snapshot.v1\",\"graphGenerationId\":\"g\"}"})
    void missingOrUnreadableGenerationHeaderCannotAttestServing(String body) throws IOException {
        Path file = root.resolve("graph.json");
        Files.writeString(file, body);

        assertThat(GraphSnapshotStore.peekGenerations(file)).isEmpty();
    }

    @Test
    void cacheCannotServeAnOldIdentityWithMatchingFileTimestampsAndSize() throws Exception {
        var store = new CachingGraphSnapshotStore();
        Path file = root.resolve("graph.json");
        store.save(file, store.build("gen-1", "gen-1", List.of(), List.of()));
        String plain;
        try (var gzip = new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            plain = new String(gzip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        Files.writeString(file, plain);
        var old = store.load(file);
        var mtime = Files.getLastModifiedTime(file);
        var size = Files.size(file);
        Files.writeString(file, plain.replace("gen-1", "gen-2"));
        Files.setLastModifiedTime(file, mtime);
        assertThat(Files.size(file)).isEqualTo(size);

        assertThat(store.load(file)).isNotSameAs(old).satisfies(snapshot -> {
            assertThat(snapshot.artifactGenerationId()).isEqualTo("gen-2");
            assertThat(snapshot.graphGenerationId()).isEqualTo("gen-2");
        });
    }

    @Test
    void noHeaderIsInventedForAMissingFile() {
        assertThat(GraphSnapshotStore.peekGenerations(root.resolve("missing.json"))).isEmpty();
    }
}
