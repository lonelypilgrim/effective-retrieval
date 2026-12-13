package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService.AggregationBucket;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.GroupBy;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 REVISE fold (FR-025/AC-018) — {@code query_graph} closes the "REAL, NOT-YET-CLOSED gap"
 * documented in {@link LexicalWalkSurfaceEnumerationTest}'s javadoc: its bounded BFS/aggregation
 * ({@link GraphQueryEngine}) previously read {@code snapshot.neighborsOut}/{@code neighborsIn} directly
 * in the unrestricted ({@code edgeTypes} empty) branch, so it could cross a {@code lexical.*} edge by
 * default. It is now a gated unrestricted walk surface exactly like impact/traverse/explain_flow —
 * except {@code query_graph} carries no {@code RetrievalControls}/{@code includeLexical} field, so the
 * ONLY opt-in mechanism is naming the {@code lexical.*} type explicitly in {@code edgeTypes} (the
 * existing FR-020/FR-021 scoped-opt-in symmetry).
 *
 * <p>Covers BOTH {@code query_graph} modes: node-set reachability ({@code groupBy=null}) and EDGE_TYPE
 * aggregation, both from-scoped AND whole-graph (bare {@code fromArtifactId=null}).
 */
class QueryGraphLexicalExclusionTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }

    private RetrievalService index(Path root, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                root);
    }

    private static final String START = "java.class:Start";
    private static final String CALLEE = "java.class:Callee";
    private static final String CONFIG = "config.property:db.vfs.driver";
    private static final String LEXICAL_TYPE = "lexical.resolves_config_key";

    private RetrievalService fixture() {
        List<Artifact> artifacts = List.of(
                artifact(START, "java.class"), artifact(CALLEE, "java.class"), artifact(CONFIG, "config.property"));
        List<Link> links = List.of(
                link(START, CALLEE, "calls", Confidence.EXACT),
                link(START, CONFIG, LEXICAL_TYPE, Confidence.HEURISTIC));
        return index(projectRoot, artifacts, links);
    }

    // ----- node-set reachability -----

    @Test
    void unrestrictedNodeSetExcludesTheLexicalOnlyTarget() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                START, Set.of(), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(result.nodes()).extracting(GraphNodeRef::artifactId).containsExactly(CALLEE);
        assertThat(result.nodes()).extracting(GraphNodeRef::artifactId).doesNotContain(CONFIG);
    }

    @Test
    void explicitlyNamedLexicalEdgeTypeSurfacesTheLexicalTarget() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                START, Set.of(LEXICAL_TYPE), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(result.nodes()).extracting(GraphNodeRef::artifactId).containsExactly(CONFIG);
    }

    // ----- from-scoped EDGE_TYPE aggregation -----

    @Test
    void unrestrictedFromScopedEdgeTypeAggregationExcludesTheLexicalBucket() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                START, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(result.buckets()).extracting(AggregationBucket::key).containsExactly("calls");
    }

    @Test
    void explicitlyNamedLexicalEdgeTypeSurfacesTheLexicalBucket() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                START, Set.of(LEXICAL_TYPE), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(result.buckets()).extracting(AggregationBucket::key).containsExactly(LEXICAL_TYPE);
    }

    // ----- whole-graph (bare from=null) EDGE_TYPE aggregation -----

    @Test
    void unrestrictedWholeGraphEdgeTypeAggregationExcludesTheLexicalBucket() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(result.buckets()).extracting(AggregationBucket::key).containsExactly("calls");
    }

    @Test
    void explicitlyNamedLexicalEdgeTypeSurfacesTheLexicalBucketWholeGraph() {
        RetrievalService service = fixture();
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(LEXICAL_TYPE), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(result.buckets()).extracting(AggregationBucket::key).containsExactly(LEXICAL_TYPE);
    }
}
