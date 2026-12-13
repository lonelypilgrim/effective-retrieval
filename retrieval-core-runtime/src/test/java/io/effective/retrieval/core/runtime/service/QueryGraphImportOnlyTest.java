package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T032, W7): {@code query_graph} with empty {@code edgeTypes} neither reaches through nor counts an
 * import-only link (the node-set walk and the whole-graph edge-type aggregation); naming the type admits it. Its
 * rows are nodes and buckets, which name no crossed link, so they carry no {@code linkSites}.
 */
class QueryGraphImportOnlyTest {

    @TempDir
    Path projectRoot;

    private RetrievalService.GraphQueryResult query(String from, Set<String> edgeTypes,
            RetrievalService.GroupBy groupBy) {
        return ImportOnlyWalkFixture.service(projectRoot).queryGraph(new RetrievalService.GraphQueryRequest(from,
                edgeTypes, RetrievalService.Direction.INCOMING, 1, Map.of(), groupBy, 50, 10_000));
    }

    @Test
    void theUnscopedNodeSetSkipsTheImportOnlyDependent() {
        assertThat(query(T, Set.of(), null).nodes()).extracting(RetrievalService.GraphNodeRef::artifactId)
                .containsExactly(U);
        assertThat(query(T, Set.of(TYPE), null).nodes()).extracting(RetrievalService.GraphNodeRef::artifactId)
                .containsExactlyInAnyOrder(U, V);
    }

    @Test
    void theWholeGraphEdgeTypeCountSkipsItUnlessNamed() {
        assertThat(query(null, Set.of(), RetrievalService.GroupBy.EDGE_TYPE).buckets())
                .extracting(RetrievalService.AggregationBucket::key, RetrievalService.AggregationBucket::count)
                .containsExactlyInAnyOrder(tuple("declares", 2L), tuple("calls", 1L), tuple(TYPE, 1L));
        assertThat(query(null, Set.of(TYPE), RetrievalService.GroupBy.EDGE_TYPE).buckets())
                .extracting(RetrievalService.AggregationBucket::key, RetrievalService.AggregationBucket::count)
                .containsExactly(tuple(TYPE, 3L));
    }
}
