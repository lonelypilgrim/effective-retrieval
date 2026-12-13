package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 138: the on-disk graph snapshot is gzip-framed (small footprint) and round-trips losslessly +
 * deterministically; {@code load} auto-detects gzip vs plain JSON (pre-138 back-compat); a corrupt file
 * raises {@link GraphSnapshotLoadException}.
 */
class GraphSnapshotStoreCompressionTest {

    @TempDir
    Path tempDir;

    /** A snapshot large enough that gzip compression dominates the ~18-byte header (avoids the tiny-input edge). */
    private GraphSnapshot largeSnapshot() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            artifacts.add(MigrationFixtures.artifact("java.class:Node" + i));
            if (i > 0) {
                links.add(MigrationFixtures.link("java.class:Node" + (i - 1), "java.class:Node" + i, "calls"));
            }
        }
        return new GraphSnapshotStore().build("gen-large", "gen-large", artifacts, links);
    }

    @Test
    void savedSnapshotIsGzipFramedAndMateriallySmallerThanPlainJson() throws Exception {
        Path file = tempDir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, largeSnapshot());

        byte[] header = new byte[2];
        try (var in = Files.newInputStream(file)) {
            assertThat(in.read(header)).isEqualTo(2);
        }
        // SC-001: gzip magic 0x1f 0x8b.
        assertThat(header[0] & 0xff).isEqualTo(0x1f);
        assertThat(header[1] & 0xff).isEqualTo(0x8b);

        long gzipSize = Files.size(file);
        long plainSize;  // the decompressed bytes ARE the plain JSON the old format would have written
        try (GZIPInputStream gz = new GZIPInputStream(Files.newInputStream(file))) {
            plainSize = gz.readAllBytes().length;
        }
        assertThat((double) gzipSize)
                .as("gzip (%d) must be <= 30%% of plain JSON (%d)", gzipSize, plainSize)
                .isLessThanOrEqualTo(0.30 * plainSize);
    }

    @Test
    void roundTripIsLossless() {
        GraphSnapshot original = largeSnapshot();
        Path file = tempDir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, original);

        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        assertThat(loaded.artifactCount()).isEqualTo(original.artifactCount());
        assertThat(loaded.linkCount()).isEqualTo(original.linkCount());
        assertThat(loaded.graphGenerationId()).isEqualTo(original.graphGenerationId());
        assertThat(loaded.artifactGenerationId()).isEqualTo(original.artifactGenerationId());
    }

    @Test
    void saveLoadSaveIsByteIdentical() throws Exception {
        GraphSnapshot original = largeSnapshot();
        Path first = tempDir.resolve("first.json");
        new GraphSnapshotStore().save(first, original);
        GraphSnapshot loaded = new GraphSnapshotStore().load(first);
        Path second = tempDir.resolve("second.json");
        new GraphSnapshotStore().save(second, loaded);

        // SC-004: deterministic gzip (MTIME=0) ⇒ identical bytes for identical content.
        assertThat(Files.readAllBytes(second)).isEqualTo(Files.readAllBytes(first));
    }

    @Test
    void aPlainJsonSnapshotStillLoadsViaAutoDetect() throws Exception {
        // SC-003: write a PLAIN (uncompressed) JSON file by decompressing a gzip save, then load it — the
        // auto-detect routes a non-gzip file to the plain reader. Value-equivalent.
        GraphSnapshot original = largeSnapshot();
        Path gzipFile = tempDir.resolve("snapshot.json.gz");
        new GraphSnapshotStore().save(gzipFile, original);
        Path plainFile = tempDir.resolve("snapshot-plain.json");
        try (GZIPInputStream gz = new GZIPInputStream(Files.newInputStream(gzipFile));
                OutputStream out = Files.newOutputStream(plainFile)) {
            gz.transferTo(out);
        }
        // sanity: the plain file is NOT gzip-framed.
        byte[] head = new byte[2];
        try (var in = Files.newInputStream(plainFile)) {
            assertThat(in.read(head)).isEqualTo(2);
        }
        assertThat(head[0] & 0xff).isNotEqualTo(0x1f);

        GraphSnapshot loaded = new GraphSnapshotStore().load(plainFile);
        assertThat(loaded.artifactCount()).isEqualTo(original.artifactCount());
        assertThat(loaded.linkCount()).isEqualTo(original.linkCount());
    }

    @Test
    void truncatedGzipBodyRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, largeSnapshot());
        byte[] full = Files.readAllBytes(file);
        // Keep the gzip magic but truncate the body → decompression fails on read.
        Files.write(file, java.util.Arrays.copyOf(full, full.length / 2));

        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    @Test
    void nonGzipGarbageRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("snapshot.json");
        Files.write(file, "this is not gzip and not json".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    @Test
    void emptyFileRaisesGraphSnapshotLoadException() throws Exception {
        Path file = tempDir.resolve("snapshot.json");
        Files.write(file, new byte[0]);
        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }
}
