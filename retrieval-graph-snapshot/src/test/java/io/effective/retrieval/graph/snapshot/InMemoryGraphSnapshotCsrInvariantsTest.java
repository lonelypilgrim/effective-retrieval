package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T009 (SC-006 / FR-010).
 *
 * <p>Verifies the CSR (Compressed Sparse Row) adjacency invariants of
 * {@link InMemoryGraphSnapshot} across a full edge-case matrix.
 *
 * <p>The test is in the same package as {@link InMemoryGraphSnapshot} to
 * access package-private fields directly (no reflection brittleness).
 *
 * <p>Coverage (FR-010):
 * <ul>
 *   <li>{@code forwardOffsets.length == artifactCount + 1}</li>
 *   <li>{@code forwardOffsets[artifactCount] == dedupedLinkCount}</li>
 *   <li>{@code forwardOffsets} is monotonically non-decreasing</li>
 *   <li>Reverse-adjacency symmetry: every {@code (src, dst)} in forward CSR
 *       has a corresponding {@code (dst, src)} in reverse CSR</li>
 *   <li>{@code idToHandle.size() == idTable.length == artifactCount}</li>
 *   <li>Every {@code linkSourceHandles[i]} and {@code linkTargetHandles[i]}
 *       is in {@code [0, artifactCount)}</li>
 *   <li>Per-source neighbor-count invariant (critique O1): for each handle h,
 *       {@code forwardOffsets[h+1] - forwardOffsets[h]} equals the count of
 *       dedup'd links with {@code linkSourceHandles[i] == h}</li>
 * </ul>
 *
 * <p>Edge-case matrix:
 * <ul>
 *   <li>Empty graph</li>
 *   <li>Single-node graph (no edges)</li>
 *   <li>Self-loop (A → A)</li>
 *   <li>Parallel edges (A → B added twice, post-{@code Link.merge} dedup)</li>
 *   <li>Zero-degree node (graph with 2 nodes but only edges between them; one orphan)</li>
 *   <li>Orphan artifact (no incident edges)</li>
 *   <li>Baseline 5-node/7-edge graph from {@link MigrationFixtures#sampleInMemorySnapshot()}</li>
 *   <li>Large random graph ({@code largeRandomSnapshot(10000, 50000, 42L)})</li>
 * </ul>
 */
class InMemoryGraphSnapshotCsrInvariantsTest {

    // ===== Helper: assert full CSR invariant set on any InMemoryGraphSnapshot =====

    private static void assertCsrInvariants(InMemoryGraphSnapshot snap, String context) {
        int artifactCount = (int) snap.artifactCount();
        int linkCount = (int) snap.linkCount();

        // (1) forwardOffsets.length == artifactCount + 1
        assertThat(snap.forwardOffsets.length)
                .as("[%s] forwardOffsets.length must equal artifactCount + 1", context)
                .isEqualTo(artifactCount + 1);

        // (2) forwardOffsets[artifactCount] == dedupedLinkCount
        assertThat(snap.forwardOffsets[artifactCount])
                .as("[%s] forwardOffsets[artifactCount] must equal linkCount", context)
                .isEqualTo(linkCount);

        // (3) forwardOffsets is monotonically non-decreasing
        for (int i = 0; i < snap.forwardOffsets.length - 1; i++) {
            assertThat(snap.forwardOffsets[i + 1])
                    .as("[%s] forwardOffsets must be non-decreasing at index %d", context, i)
                    .isGreaterThanOrEqualTo(snap.forwardOffsets[i]);
        }

        // (4) reverseOffsets invariants symmetric to forward
        assertThat(snap.reverseOffsets.length)
                .as("[%s] reverseOffsets.length must equal artifactCount + 1", context)
                .isEqualTo(artifactCount + 1);
        assertThat(snap.reverseOffsets[artifactCount])
                .as("[%s] reverseOffsets[artifactCount] must equal linkCount", context)
                .isEqualTo(linkCount);
        for (int i = 0; i < snap.reverseOffsets.length - 1; i++) {
            assertThat(snap.reverseOffsets[i + 1])
                    .as("[%s] reverseOffsets must be non-decreasing at index %d", context, i)
                    .isGreaterThanOrEqualTo(snap.reverseOffsets[i]);
        }

        // (5) idToHandle.size() == idTable.length == artifactCount
        assertThat(snap.idToHandle.size())
                .as("[%s] idToHandle.size() must equal artifactCount", context)
                .isEqualTo(artifactCount);
        assertThat(snap.idTable.length)
                .as("[%s] idTable.length must equal artifactCount", context)
                .isEqualTo(artifactCount);

        // (6) Every linkSourceHandles[i] and linkTargetHandles[i] in [0, artifactCount)
        for (int i = 0; i < linkCount; i++) {
            assertThat(snap.linkSourceHandles[i])
                    .as("[%s] linkSourceHandles[%d] must be in [0, artifactCount)", context, i)
                    .isGreaterThanOrEqualTo(0)
                    .isLessThan(artifactCount);
            assertThat(snap.linkTargetHandles[i])
                    .as("[%s] linkTargetHandles[%d] must be in [0, artifactCount)", context, i)
                    .isGreaterThanOrEqualTo(0)
                    .isLessThan(artifactCount);
        }

        // (7) Reverse-adjacency symmetry: for every (src, dst) in forward CSR,
        //     the reverse pair (dst, src) appears in reverse CSR
        // Build a multiset of (srcHandle, tgtHandle) pairs from forward CSR
        Map<String, Integer> forwardEdges = new HashMap<>();
        for (int h = 0; h < artifactCount; h++) {
            for (int pos = snap.forwardOffsets[h]; pos < snap.forwardOffsets[h + 1]; pos++) {
                int ord = snap.forwardNeighbors[pos];
                String key = snap.linkSourceHandles[ord] + "->" + snap.linkTargetHandles[ord];
                forwardEdges.merge(key, 1, Integer::sum);
            }
        }

        Map<String, Integer> reverseEdges = new HashMap<>();
        for (int h = 0; h < artifactCount; h++) {
            for (int pos = snap.reverseOffsets[h]; pos < snap.reverseOffsets[h + 1]; pos++) {
                int ord = snap.reverseNeighbors[pos];
                // Reverse CSR groups by target; the edge ordinal still has (src, tgt) meaning
                // so for symmetry we check src,tgt in the reverse map too
                String key = snap.linkSourceHandles[ord] + "->" + snap.linkTargetHandles[ord];
                reverseEdges.merge(key, 1, Integer::sum);
            }
        }

        assertThat(forwardEdges)
                .as("[%s] Forward CSR edge multiset must equal reverse CSR edge multiset (same edges, different grouping)", context)
                .isEqualTo(reverseEdges);

        // (8) Per-source neighbor-count invariant (critique O1):
        //     forwardOffsets[h+1] - forwardOffsets[h] == count of edges with linkSourceHandles[i] == h
        int[] expectedOutDegrees = new int[artifactCount];
        for (int i = 0; i < linkCount; i++) {
            expectedOutDegrees[snap.linkSourceHandles[i]]++;
        }
        for (int h = 0; h < artifactCount; h++) {
            int sliceDegree = snap.forwardOffsets[h + 1] - snap.forwardOffsets[h];
            assertThat(sliceDegree)
                    .as("[%s] forwardOffsets[%d+1] - forwardOffsets[%d] must equal out-degree of handle %d",
                            context, h, h, h)
                    .isEqualTo(expectedOutDegrees[h]);
        }

        // Symmetric for reverse: reverseOffsets[h+1] - reverseOffsets[h] == count of edges with linkTargetHandles[i] == h
        int[] expectedInDegrees = new int[artifactCount];
        for (int i = 0; i < linkCount; i++) {
            expectedInDegrees[snap.linkTargetHandles[i]]++;
        }
        for (int h = 0; h < artifactCount; h++) {
            int sliceDegree = snap.reverseOffsets[h + 1] - snap.reverseOffsets[h];
            assertThat(sliceDegree)
                    .as("[%s] reverseOffsets[%d+1] - reverseOffsets[%d] must equal in-degree of handle %d",
                            context, h, h, h)
                    .isEqualTo(expectedInDegrees[h]);
        }
    }

    // ===== Edge case: empty graph =====

    @Test
    void emptyCsrInvariants() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("empty")
                .graphGenerationId("empty")
                .build();

        assertCsrInvariants(snap, "empty graph");
        assertThat(snap.forwardOffsets).as("empty: forwardOffsets is [0]").containsExactly(0);
        assertThat(snap.reverseOffsets).as("empty: reverseOffsets is [0]").containsExactly(0);
    }

    // ===== Edge case: single-node graph =====

    @Test
    void singleNodeCsrInvariants() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("single")
                .graphGenerationId("single")
                .addArtifact(MigrationFixtures.artifact("java.class:Only"))
                .build();

        assertCsrInvariants(snap, "single-node graph");
        assertThat(snap.forwardOffsets)
                .as("single-node: forwardOffsets is [0, 0]")
                .containsExactly(0, 0);
    }

    // ===== Edge case: self-loop =====

    @Test
    void selfLoopCsrInvariants() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("self-loop")
                .graphGenerationId("self-loop")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:A", "calls"))
                .build();

        assertCsrInvariants(snap, "self-loop");
        assertThat(snap.linkCount()).as("self-loop: 1 dedup'd link").isEqualTo(1);
        assertThat(snap.artifactCount()).as("self-loop: 1 artifact").isEqualTo(1);

        // Self-loop appears in both neighborsOut(A) and neighborsIn(A)
        List<String> out = new ArrayList<>();
        snap.neighborsOut("java.class:A").forEach(out::add);
        assertThat(out).as("self-loop: neighborsOut(A) contains A").containsExactly("java.class:A");

        List<String> in = new ArrayList<>();
        snap.neighborsIn("java.class:A").forEach(in::add);
        assertThat(in).as("self-loop: neighborsIn(A) contains A").containsExactly("java.class:A");
    }

    // ===== Edge case: parallel edges (post-dedup) =====

    @Test
    void parallelEdgesCollapsedByLinkMerge() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("parallel-edges")
                .graphGenerationId("parallel-edges")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addArtifact(MigrationFixtures.artifact("java.class:B"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:B", "calls"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:B", "calls")) // duplicate
                .build();

        assertCsrInvariants(snap, "parallel-edges (post-dedup)");
        assertThat(snap.linkCount())
                .as("parallel edges with same (src, type, tgt) must dedup to 1 link").isEqualTo(1);
    }

    // ===== Edge case: zero-degree node (orphan artifact) =====

    @Test
    void zeroDegreeNodeAndOrphanCsrInvariants() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("orphan")
                .graphGenerationId("orphan")
                .addArtifact(MigrationFixtures.artifact("java.class:Connected"))
                .addArtifact(MigrationFixtures.artifact("java.class:Orphan"))
                .addLink(MigrationFixtures.link("java.class:Connected", "java.class:Connected", "self"))
                .build();

        assertCsrInvariants(snap, "orphan artifact");

        // Orphan has zero degree in both directions
        assertThat(snap.neighborsOut("java.class:Orphan").iterator().hasNext())
                .as("orphan: neighborsOut must be empty").isFalse();
        assertThat(snap.neighborsIn("java.class:Orphan").iterator().hasNext())
                .as("orphan: neighborsIn must be empty").isFalse();
    }

    // ===== Edge case: baseline 5-node/7-edge graph =====

    @Test
    void sampleSnapshotCsrInvariants() {
        GraphSnapshot gs = MigrationFixtures.sampleInMemorySnapshot();
        assertThat(gs).isInstanceOf(InMemoryGraphSnapshot.class);
        InMemoryGraphSnapshot snap = (InMemoryGraphSnapshot) gs;

        assertCsrInvariants(snap, "5-node/7-edge sample");
        assertThat(snap.artifactCount()).as("sample: 5 artifacts").isEqualTo(5);
        assertThat(snap.linkCount()).as("sample: 7 links").isEqualTo(7);
    }

    // ===== Edge case: large random graph =====

    @Test
    void largeRandomSnapshotCsrInvariants() {
        GraphSnapshot gs = MigrationFixtures.largeRandomSnapshot(10_000, 50_000, 42L);
        assertThat(gs).isInstanceOf(InMemoryGraphSnapshot.class);
        InMemoryGraphSnapshot snap = (InMemoryGraphSnapshot) gs;

        // Large random graphs deduplicate links, so linkCount ≤ 50,000
        assertThat(snap.artifactCount()).as("large: 10000 artifacts").isEqualTo(10_000);
        assertThat(snap.linkCount())
                .as("large: linkCount must be ≤ 50000 (dedup may reduce it)")
                .isLessThanOrEqualTo(50_000);

        assertCsrInvariants(snap, "large random 10K/50K");
    }

    // ===== Edge case: multi-node graph with diverse adjacency =====

    @Test
    void multiNodeDiverseGraphCsrInvariants() {
        // Nodes: A, B, C, D with various edge patterns
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("diverse")
                .graphGenerationId("diverse")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addArtifact(MigrationFixtures.artifact("java.class:B"))
                .addArtifact(MigrationFixtures.artifact("java.class:C"))
                .addArtifact(MigrationFixtures.artifact("java.class:D"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:B", "calls"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:C", "calls"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:D", "calls"))
                .addLink(MigrationFixtures.link("java.class:B", "java.class:C", "calls"))
                .addLink(MigrationFixtures.link("java.class:C", "java.class:A", "calls"))  // back edge
                .build();

        assertCsrInvariants(snap, "diverse 4-node graph");
        assertThat(snap.artifactCount()).as("diverse: 4 artifacts").isEqualTo(4);
        assertThat(snap.linkCount()).as("diverse: 5 links").isEqualTo(5);

        // Verify high-degree node A: out-degree = 3
        long outA = StreamSupport.stream(snap.neighborsOut("java.class:A").spliterator(), false).count();
        assertThat(outA).as("diverse: A has 3 outgoing neighbors").isEqualTo(3);
    }
}
