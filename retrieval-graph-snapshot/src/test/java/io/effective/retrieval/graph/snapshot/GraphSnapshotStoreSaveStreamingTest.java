package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 054 task T022 (FR-011, SC-007, SC-010).
 *
 * <p>Verifies the {@link GraphSnapshotStore#save} streaming
 * {@code JsonGenerator} path: (a) round-trip through {@code load(...)}
 * is value-equal to the source (SC-007); (b) the on-disk output is
 * compact (no pretty-printer); (c) the temp-file pattern leaves either
 * the prior file intact or no orphan on failure (SC-010); (d) saves to
 * the same path across multiple invocations are idempotent.
 *
 * <p>Feature 055 migration (T022): {@code snapshot.links()} →
 * {@code snapshot.linksUnboundedScan()} / {@code snapshot.linkCount()};
 * Map-shaped adjacency assertions replaced with
 * {@code neighborsOut(id)} / {@code neighborsIn(id)}.
 */
class GraphSnapshotStoreSaveStreamingTest {

    @TempDir
    Path tempDir;

    @Test
    void saveThenLoadRoundTripsToValueEqualSnapshot() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Link ab = MigrationFixtures.link("java.class:A", "java.class:B", "calls");
        GraphSnapshot original = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(a, b), List.of(ab));

        Path file = tempDir.resolve("roundtrip.json");
        new GraphSnapshotStore().save(file, original);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        // Value-equivalent (per spec value-equivalent definition):
        //   - generation ids match
        //   - artifact count and IDs match IGNORING searchableText
        //   - link count matches
        //   - adjacency agrees
        assertThat(loaded.artifactGenerationId()).isEqualTo(original.artifactGenerationId());
        assertThat(loaded.graphGenerationId()).isEqualTo(original.graphGenerationId());
        assertThat(loaded.artifactCount()).isEqualTo(original.artifactCount());
        List<String> origIds = StreamSupport.stream(original.artifacts().spliterator(), false)
                .map(Artifact::id).toList();
        List<String> loadedIds = StreamSupport.stream(loaded.artifacts().spliterator(), false)
                .map(Artifact::id).toList();
        assertThat(loadedIds).containsExactlyInAnyOrderElementsOf(origIds);
        assertThat(loaded.linkCount()).isEqualTo(original.linkCount());
        assertThat(loaded.neighborsOut("java.class:A"))
                .containsExactlyElementsOf(
                        StreamSupport.stream(original.neighborsOut("java.class:A").spliterator(), false)
                                .toList());
        assertThat(loaded.neighborsIn("java.class:B"))
                .containsExactlyElementsOf(
                        StreamSupport.stream(original.neighborsIn("java.class:B").spliterator(), false)
                                .toList());
    }

    @Test
    void saveOutputIsCompactJsonWithoutPrettyPrinter() throws IOException {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(a), List.of());

        Path file = tempDir.resolve("compact.json");
        new GraphSnapshotStore().save(file, snapshot);

        // Feature 138: the saved file is gzip-framed — decompress to assert the JSON is compact.
        String content;
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            content = new String(gz.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        // Pretty-printed JSON would contain `\n  "schemaVersion"` (indented).
        // Compact output has no newlines between fields.
        // Allow up to 1 newline (some Jackson configurations include a trailing
        // newline at end-of-file, but no internal multi-line indentation).
        long newlineCount = content.chars().filter(c -> c == '\n').count();
        assertThat(newlineCount)
                .as("Compact JSON output should have no internal newlines (got: %d)", newlineCount)
                .isLessThanOrEqualTo(1);
        // Pretty-printer uses 2-space indentation; compact output has none.
        assertThat(content).doesNotContain("\n  \"");
    }

    @Test
    void saveLeavesPriorFileIntactWhenWriteSucceedsTwice() throws IOException {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        GraphSnapshot v1 = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(a), List.of());
        GraphSnapshot v2 = new GraphSnapshotStore().build("gen-2", "gen-2", List.of(a, b), List.of());

        Path file = tempDir.resolve("twice.json");
        new GraphSnapshotStore().save(file, v1);
        long firstSize = Files.size(file);
        assertThat(firstSize).isGreaterThan(0);

        new GraphSnapshotStore().save(file, v2);
        long secondSize = Files.size(file);
        assertThat(secondSize).isGreaterThan(firstSize);

        // Reload — should be v2, not v1
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        assertThat(loaded.artifactGenerationId()).isEqualTo("gen-2");
        assertThat(loaded.artifactCount()).isEqualTo(2);

        // No orphan .tmp.* files left behind
        try (Stream<Path> entries = Files.list(tempDir)) {
            List<String> names = entries.map(p -> p.getFileName().toString()).toList();
            assertThat(names).noneMatch(name -> name.contains(".tmp."));
        }
    }

    @Test
    void corruptedFileRaisesGraphSnapshotLoadExceptionNotPartialSnapshot() throws IOException {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(a), List.of());

        Path file = tempDir.resolve("corrupt.json");
        new GraphSnapshotStore().save(file, snapshot);

        // Truncate the file mid-record to simulate a crash or corruption.
        long fullSize = Files.size(file);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(fullSize / 2);
        }

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }
}
