package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (C1, T009a): the canonical {@code ORDER_MAP_ENTRIES_BY_KEYS} snapshot mapper makes the
 * on-disk snapshot byte-deterministic ACROSS JVMs even when {@code Artifact.fields} ({@code Map.copyOf},
 * SALT32L-reseeded iteration order) is built with a different insertion order. The lever-(a) canonical
 * signature bytes are stable under the same shuffle.
 */
class GraphSnapshotCanonicalSerializationTest {

    @TempDir
    Path tempDir;

    private static Artifact artifactWithFields(Map<String, Object> fields) {
        return new Artifact("java.class:Shuffle", "java.class", "root", "Shuffle", "Shuffle",
                "summary", "", "src/Shuffle.java", fields, "graph-test", "gen-1",
                List.of(new Evidence("graph-test", "src/Shuffle.java", 1, 1, "java.class:Shuffle",
                        "fixture", Confidence.EXACT)));
    }

    private static Map<String, Object> orderA() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("alpha", "1");
        m.put("beta", "2");
        m.put("gamma", "3");
        m.put("delta", "4");
        return m;
    }

    private static Map<String, Object> orderB() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("delta", "4");
        m.put("gamma", "3");
        m.put("beta", "2");
        m.put("alpha", "1");
        return m;
    }

    private GraphSnapshot snapshotWith(Map<String, Object> fields) {
        Artifact a = artifactWithFields(fields);
        Link link = new Link("calls|a|b", "java.class:Shuffle", "java.class:Shuffle", "calls",
                Confidence.EXACT, "self", Map.of(), "graph-test", "gen-1",
                List.of(new Evidence("graph-test", "src/Shuffle.java", 1, 1, "self", "fixture",
                        Confidence.EXACT)));
        return new GraphSnapshotStore().build("gen-1", "gen-1", List.of(a), List.of(link));
    }

    @Test
    void shuffledFieldsInsertionOrderProducesByteIdenticalSnapshot() {
        Path fileA = tempDir.resolve("a.json");
        Path fileB = tempDir.resolve("b.json");
        new GraphSnapshotStore().save(fileA, snapshotWith(orderA()));
        new GraphSnapshotStore().save(fileB, snapshotWith(orderB()));
        assertThat(gunzip(fileA))
                .as("canonical sorted-key serialization makes the snapshot byte-identical across insertion orders")
                .isEqualTo(gunzip(fileB));
    }

    @Test
    void canonicalArtifactSignatureBytesStableUnderShuffleAndElideGeneration() {
        Artifact a = artifactWithFields(orderA());
        Artifact b = artifactWithFields(orderB());
        assertThat(GraphSnapshotStore.canonicalArtifactBytes(a))
                .as("canonical artifact bytes stable under fields insertion-order shuffle")
                .isEqualTo(GraphSnapshotStore.canonicalArtifactBytes(b));

        // generationId is normalized away: two artifacts differing only in generationId hash equal.
        Artifact withDiffGen = new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                a.summary(), a.searchableText(), a.sourceLocation(), a.fields(), a.producer(),
                "DIFFERENT-GEN", a.evidence());
        assertThat(GraphSnapshotStore.canonicalArtifactBytes(withDiffGen))
                .as("generationId normalized → not part of the signature")
                .isEqualTo(GraphSnapshotStore.canonicalArtifactBytes(a));
    }

    private static byte[] gunzip(Path file) {
        try (var in = new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            return in.readAllBytes();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
