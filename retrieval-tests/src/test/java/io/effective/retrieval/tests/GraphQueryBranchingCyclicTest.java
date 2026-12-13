package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.GroupBy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 204 — branching + cyclic reachability coverage (the linear {@link GraphQueryFixture} cannot
 * exercise fan-out dedup, diamond convergence, same-depth id ordering, or cycle termination). The Hub
 * fixture's {@code calls} graph is: root→left, root→right, left→leaf, right→leaf, leaf→root (a diamond
 * that cycles back). Pinned constants are MEASURED on this fixture (2026-06-12).
 */
class GraphQueryBranchingCyclicTest {

    private static final String ROOT = "java.method:com.acme.Hub#root()";
    private static final String LEFT = "java.method:com.acme.Hub#left()";
    private static final String RIGHT = "java.method:com.acme.Hub#right()";
    private static final String LEAF = "java.method:com.acme.Hub#leaf()";

    @Test
    void diamondReachabilityDedupesTheConvergedLeafAndExcludesTheCycleOrigin(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                ROOT, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        // d1: left, right (id asc); d2: leaf (reached from BOTH left and right, deduped to one node).
        // leaf→root closes the cycle but root is the origin (depth 0) and is excluded from the set.
        assertThat(ids(result)).containsExactly(LEFT, RIGHT, LEAF);
        assertThat(depths(result)).containsExactly(1, 1, 2);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void sameDepthNodesAreOrderedByIdAscending(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                ROOT, Set.of("calls"), Direction.OUTGOING, 1, Map.of(), null, 50, 10_000));
        // depth 1 fan-out: left then right (id asc), with a depth-frontier truncation (leaf is one hop deeper).
        assertThat(ids(result)).containsExactly(LEFT, RIGHT);
        assertThat(diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED).details())
                .containsEntry("bound", "depth");
    }

    @Test
    void cycleDoesNotInfiniteLoopAndExpansionCountIsBounded(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                LEAF, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        // leaf→root→{left,right}→leaf(visited). Reachable from leaf (origin excluded): root(d1), left(d2),
        // right(d2). Sorted (depth asc, id asc): root, left, right.
        assertThat(ids(result)).containsExactly(ROOT, LEFT, RIGHT);
        assertThat(depths(result)).containsExactly(1, 2, 2);
        // 4 distinct nodes visited (leaf, root, left, right); the cycle back to leaf does not re-expand.
        assertThat(result.expansionCount()).isEqualTo(4);
    }

    @Test
    void edgeTypeAggregationOverTheCyclicGraphCountsEachEdgeOnce(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 100_000));
        // 5 distinct calls edges: root→left, root→right, left→leaf, right→leaf, leaf→root.
        assertThat(buckets(result)).containsExactly("calls=5");
    }

    @Test
    void bothDirectionFromLeafReachesEveryOtherMethod(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                LEAF, Set.of("calls"), Direction.BOTH, 8, Map.of(), null, 50, 10_000));
        // leaf connects to left+right (incoming) and root (outgoing) at d1; root→{left,right} already at d1.
        assertThat(ids(result)).containsExactlyInAnyOrder(ROOT, LEFT, RIGHT);
    }

    // ===== helpers =====

    private static RetrievalService index(Path root) throws IOException {
        write(root, "src/main/java/com/acme/Hub.java", """
                package com.acme;
                public class Hub {
                    public int root() { return left() + right(); }
                    public int left() { return leaf(); }
                    public int right() { return leaf(); }
                    public int leaf() { return root() % 7; }
                }
                """);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return service;
    }

    private static List<String> ids(GraphQueryResult result) {
        return result.nodes().stream().map(GraphNodeRef::artifactId).toList();
    }

    private static List<Integer> depths(GraphQueryResult result) {
        return result.nodes().stream().map(GraphNodeRef::depth).toList();
    }

    private static List<String> buckets(GraphQueryResult result) {
        return result.buckets().stream().map(b -> b.key() + "=" + b.count()).toList();
    }

    private static Diagnostic diagnostic(GraphQueryResult result, String code) {
        return result.diagnostics().stream().filter(d -> code.equals(d.code())).findFirst()
                .orElseThrow(() -> new AssertionError("missing diagnostic " + code));
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
