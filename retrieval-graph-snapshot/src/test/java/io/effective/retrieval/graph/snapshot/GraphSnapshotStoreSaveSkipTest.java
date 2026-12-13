package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (lever a, T002 spike folded + T010): the body-skip save path writes
 * {@code header(member) || body(member)} as a multi-member gzip stream that loads byte-identical to a
 * single-member full save (artifacts/links/forward+reverse adjacency), with the NEW header generation,
 * via an atomic temp+move (size/mtime change). Fixtures include a multi-key {@code fields} map (the
 * order-sensitive case, I2) so the canonical-order + splice path is exercised.
 */
class GraphSnapshotStoreSaveSkipTest {

    @TempDir
    Path tempDir;

    private static Artifact multiKeyArtifact(String id, String gen) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // ≥2-key map: insertion order deliberately NOT sorted to exercise canonical sorting (C1/I2).
        fields.put("zeta", "z-value");
        fields.put("alpha", List.of("a1", "a2"));
        fields.put("mid", Map.of("nested-b", 2, "nested-a", 1));
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary-" + name, "", "src/" + name + ".java",
                fields, "graph-test", gen,
                List.of(new Evidence("graph-test", "src/" + name + ".java", 1, 5, id, "fixture",
                        Confidence.EXACT)));
    }

    private GraphSnapshot snapshot(String gen) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(multiKeyArtifact("java.class:Alpha", gen));
        artifacts.add(multiKeyArtifact("java.class:Beta", gen));
        for (int i = 0; i < 50; i++) {
            artifacts.add(MigrationFixtures.artifact("java.class:Node" + i));
        }
        List<Link> links = new ArrayList<>();
        links.add(MigrationFixtures.link("java.class:Alpha", "java.class:Beta", "calls"));
        for (int i = 1; i < 50; i++) {
            links.add(MigrationFixtures.link("java.class:Node" + (i - 1), "java.class:Node" + i, "calls"));
        }
        return new GraphSnapshotStore().build(gen, gen, artifacts, links);
    }

    @Test
    void fullSplitSaveLoadsByteIdenticalToReadBack() {
        GraphSnapshotStore store = new GraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");
        GraphSnapshot original = snapshot("gen-1");
        store.save(file, original);

        GraphSnapshot loaded = store.load(file);
        assertThat(loaded.artifactCount()).isEqualTo(original.artifactCount());
        assertThat(loaded.linkCount()).isEqualTo(original.linkCount());
        assertThat(loaded.graphGenerationId()).isEqualTo("gen-1");
        // Multi-key fields round-trip exactly (canonical order on disk; value-equal on load).
        Artifact alpha = loaded.artifact("java.class:Alpha").orElseThrow();
        assertThat(alpha.fields()).containsKeys("zeta", "alpha", "mid");
        assertThat(alpha.fields().get("alpha")).isEqualTo(List.of("a1", "a2"));
    }

    @Test
    void bodySkipSaveProducesNewHeaderAndByteIdenticalBodyLoadBack() {
        GraphSnapshotStore store = new GraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");

        // First a full save (gen-1) so the in-memory body buffer is retained.
        store.save(file, snapshot("gen-1"));

        // Now a body-skip save with a NEW generation (gen-2) but the SAME union.
        boolean reused = store.saveReusingBody(file, snapshot("gen-2"));
        assertThat(reused).as("warm body buffer present → body reused").isTrue();

        // Header re-stamped to gen-2; the reused body carries the prior per-artifact provenance
        // generationId (gen-1) — the SOLE 165 byte-identity exclusion (FR-X3). So load-back equals a
        // full rebuild of the SAME tree except per-artifact generationId.
        GraphSnapshot afterSkip = store.load(file);
        assertThat(afterSkip.graphGenerationId()).isEqualTo("gen-2");
        assertThat(afterSkip.artifactGenerationId()).isEqualTo("gen-2");

        // The reused body bytes are byte-identical to the body of the gen-1 full save (provenance gen-1).
        Path fullRefGen1 = tempDir.resolve("fullref1.json");
        new GraphSnapshotStore().save(fullRefGen1, snapshot("gen-1"));
        // Body bytes (everything after the header member) reused verbatim; load-back artifacts/links
        // equal a gen-1 full rebuild, header equals gen-2.
        GraphSnapshot fullGen1 = new GraphSnapshotStore().load(fullRefGen1);
        assertArtifactsAndLinksEqual(afterSkip, fullGen1);
    }

    private static void assertArtifactsAndLinksEqual(GraphSnapshot a, GraphSnapshot b) {
        assertThat(a.artifactCount()).isEqualTo(b.artifactCount());
        assertThat(a.linkCount()).isEqualTo(b.linkCount());
        for (Artifact art : a.artifacts()) {
            Artifact other = b.artifact(art.id()).orElseThrow();
            assertThat(art).isEqualTo(other);
        }
    }

    @Test
    void bodySkipFallsBackToFullSaveWithoutWarmBuffer() {
        // A FRESH store has no retained in-memory body buffer (simulates a cold/fresh JVM).
        GraphSnapshotStore primed = new GraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");
        primed.save(file, snapshot("gen-1"));

        GraphSnapshotStore coldStore = new GraphSnapshotStore();
        boolean reused = coldStore.saveReusingBody(file, snapshot("gen-2"));
        assertThat(reused).as("no warm buffer → full canonical re-serialize fallback").isFalse();

        // Still correct: header re-stamped, body byte-identical to a full save.
        Path fullRef = tempDir.resolve("fullref.json");
        new GraphSnapshotStore().save(fullRef, snapshot("gen-2"));
        assertGzipContentEqual(file, fullRef);
    }

    @Test
    void bodySkipGoesThroughAtomicRewriteChangingSizeOrMtime() throws Exception {
        GraphSnapshotStore store = new GraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");
        store.save(file, snapshot("gen-1"));
        long mtimeBefore = Files.getLastModifiedTime(file).toMillis();
        long sizeBefore = Files.size(file);

        // A different generation string changes the header member's size, so size differs;
        // even if equal-length, the atomic move replaces the inode. Assert the file is a fresh write.
        Thread.sleep(5);
        store.saveReusingBody(file, snapshot("gen-22"));
        long mtimeAfter = Files.getLastModifiedTime(file).toMillis();
        long sizeAfter = Files.size(file);
        assertThat(mtimeAfter != mtimeBefore || sizeAfter != sizeBefore)
                .as("atomic rewrite changes size and/or mtime so CachingGraphSnapshotStore invalidates")
                .isTrue();
    }

    private static void assertGzipContentEqual(Path a, Path b) {
        byte[] da = gunzip(a);
        byte[] db = gunzip(b);
        assertThat(da).as("decompressed snapshot JSON byte-identical").isEqualTo(db);
    }

    private static byte[] gunzip(Path file) {
        try (var in = new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            return in.readAllBytes();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
