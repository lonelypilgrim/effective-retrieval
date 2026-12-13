package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T010): the SHARED order-independent dedup (D5/FR-005). Duplicate ids in DIFFERENT
 * arrival orders MUST yield the IDENTICAL canonical survivor (min sourceLocation, then min id) and the
 * IDENTICAL sorted+capped merged evidence and the same duplicate-occurrence count + diagnostic.
 * Exercises oracle dimensions 2/3 in isolation.
 */
class DedupDeterminismTest {

    private Artifact occurrence(String relpath, String evidenceReason) {
        Evidence ev = new Evidence("java-source", relpath, 1, 2, "snip-" + relpath, evidenceReason,
                Confidence.INFERRED);
        return new Artifact("java.class:com.acme.Dup", "java.class", "root", "Dup", "com.acme.Dup",
                "summary", "text", relpath, Map.of(), "java-source", "gen-1", List.of(ev));
    }

    private RetrievalPlugin plugin(List<Artifact> artifacts) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("java-source", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }
        };
    }

    private Artifact retained(Path root) {
        List<Artifact> all = new ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root)).artifacts().forEach(all::add);
        return all.stream().filter(a -> a.id().equals("java.class:com.acme.Dup")).findFirst().orElseThrow();
    }

    private Artifact indexWithOrder(Path root, List<Artifact> order) {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin(order))).index(root);
        return retained(root);
    }

    @Test
    void canonicalSurvivorIsMinSourceLocationRegardlessOfArrivalOrder(@TempDir Path a, @TempDir Path b) {
        Artifact aaa = occurrence("a/Dup.java", "r-a");
        Artifact mmm = occurrence("m/Dup.java", "r-m");
        Artifact zzz = occurrence("z/Dup.java", "r-z");

        Artifact forward = indexWithOrder(a, List.of(zzz, mmm, aaa));
        Artifact reversed = indexWithOrder(b, List.of(aaa, mmm, zzz));

        // Canonical survivor = MIN sourceLocation = "a/Dup.java" in BOTH orders.
        assertThat(forward.sourceLocation()).isEqualTo("a/Dup.java");
        assertThat(reversed.sourceLocation()).isEqualTo("a/Dup.java");
        assertThat(forward.sourceLocation()).isEqualTo(reversed.sourceLocation());

        // duplicateOccurrenceCount = 3 in both.
        assertThat(forward.fields().get("duplicateOccurrenceCount")).hasToString("3");
        assertThat(reversed.fields().get("duplicateOccurrenceCount")).hasToString("3");
    }

    @Test
    void mergedEvidenceIsSortedIdenticallyRegardlessOfArrivalOrder(@TempDir Path a, @TempDir Path b) {
        Artifact aaa = occurrence("a/Dup.java", "r-a");
        Artifact mmm = occurrence("m/Dup.java", "r-m");
        Artifact zzz = occurrence("z/Dup.java", "r-z");

        Artifact forward = indexWithOrder(a, List.of(zzz, mmm, aaa));
        Artifact reversed = indexWithOrder(b, List.of(aaa, mmm, zzz));

        List<String> forwardPaths = forward.evidence().stream().map(Evidence::sourcePath).toList();
        List<String> reversedPaths = reversed.evidence().stream().map(Evidence::sourcePath).toList();
        // Evidence is sorted by sourcePath → a, m, z — identical in both arrival orders.
        assertThat(forwardPaths).containsExactly("a/Dup.java", "m/Dup.java", "z/Dup.java");
        assertThat(reversedPaths).isEqualTo(forwardPaths);
    }

    @Test
    void mergedEvidenceCappedAtEightAfterSorting(@TempDir Path root) {
        List<Artifact> many = new ArrayList<>();
        // 12 occurrences with sortable paths 00..11 → after sort+cap, the FIRST 8 (00..07) are kept.
        for (int i = 0; i < 12; i++) {
            many.add(occurrence(String.format("p%02d/Dup.java", i), "r" + i));
        }
        Artifact retained = indexWithOrder(root, many);
        assertThat(retained.evidence()).hasSize(8);
        List<String> paths = retained.evidence().stream().map(Evidence::sourcePath).toList();
        assertThat(paths).containsExactly("p00/Dup.java", "p01/Dup.java", "p02/Dup.java", "p03/Dup.java",
                "p04/Dup.java", "p05/Dup.java", "p06/Dup.java", "p07/Dup.java");
        // The occurrence count reflects ALL 12, not the capped 8.
        assertThat(retained.fields().get("duplicateOccurrenceCount")).hasToString("12");
    }
}
