package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 091b (T016, D-1, C4, SC-007): pathFilter applied in the legacy-ID / db.table fast path.
 *
 * <p>D-1: when a query hits the legacy fast path (lines 709-729 of RetrievalService), the resolved
 * artifact's :L-stripped sourceLocation MUST match the non-empty pathFilter from controls before the
 * fast path returns the single result. On non-match the code falls through to the normal filtered
 * search. An empty pathFilter leaves the branch byte-identical (SC-007).
 *
 * <p>The legacy fast path is triggered when the query is a legacy-ID format (e.g. "db.table:ORDERS")
 * that resolves to a canonical db.table artifact id (e.g.
 * "db.table:catalog=app;schema=public;table=ORDERS").
 */
class RetrievalServicePathFilterLegacyPathTest {
    @TempDir
    Path projectRoot;

    private static final String GENERATION = "generation-091b-legacy";
    private static final String CANONICAL_ID = "db.table:catalog=app;schema=public;table=ORDERS";
    private static final String TABLE_PATH = "src/main/resources/db/schema.sql";

    private RetrievalService service;

    @BeforeEach
    void setUp() {
        List<Artifact> artifacts = new ArrayList<>();
        // The db.table artifact with a legacyId field so the resolver can find it.
        Evidence tableEvidence = new Evidence("legacy-path-test", TABLE_PATH, 1, 10,
                "create table ORDERS", "fixture", Confidence.EXACT);
        artifacts.add(new Artifact(
                CANONICAL_ID, "db.table", "orders", "ORDERS", "public.ORDERS",
                "summary ORDERS", "ORDERS orders table",
                TABLE_PATH + ":L1", Map.of("legacyId", "db.table:ORDERS"),
                "db.table-source", GENERATION, List.of(tableEvidence)));
        // Additional java class at a different path so fallback has something to return.
        Evidence classEvidence = new Evidence("legacy-path-test", "src/main/java/Orders.java", 1, 1,
                "class Orders", "fixture", Confidence.EXACT);
        artifacts.add(new Artifact(
                "java.class:com.example.Orders", "java.class", "orders", "Orders",
                "com.example.Orders", "summary Orders", "ORDERS class",
                "src/main/java/Orders.java", Map.of(),
                "java-source", GENERATION, List.of(classEvidence)));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    @Test
    void emptyPathFilterLeavesFastPathByteidential() {
        // SC-007: empty pathFilter → fast path returns the db.table artifact unchanged.
        QueryFilters empty = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(empty), null);

        assertThat(response.data()).hasSize(1);
        assertThat(response.data().getFirst().artifactId()).isEqualTo(CANONICAL_ID);
    }

    @Test
    void matchingPathFilterReturnsFastPathArtifact() {
        // A glob that matches the db.table's sourceLocation → fast path returns the artifact.
        QueryFilters matching = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/db/**"));
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(matching), null);

        assertThat(response.data()).hasSize(1);
        assertThat(response.data().getFirst().artifactId()).isEqualTo(CANONICAL_ID);
    }

    @Test
    void nonMatchingPathFilterExcludesLegacyResolvedArtifact() {
        // D-1/C4: a glob that does NOT match the db.table's sourceLocation ⇒ the db.table artifact
        // is NOT returned. The query falls through / returns empty from the legacy path.
        QueryFilters noMatch = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/*.java"));
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(noMatch), null);

        // The db.table artifact (at .sql path) must NOT be returned when pathFilter=**/*.java.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .doesNotContain(CANONICAL_ID);
    }

    @Test
    void nonMatchingPathFilterFastPathFallThroughYieldsNoResultWhenNothingElseMatches() {
        // If pathFilter excludes the db.table AND nothing else matches the query → empty result.
        QueryFilters noMatchAnything = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/nonexistent/**"));
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(noMatchAnything), null);

        assertThat(response.data()).isEmpty();
    }

    @Test
    void matchingPathFilterLegacyFastPathHasPopulatedPageInfo() {
        // F-4: the legacy fast path must return a real PageInfo consistent with FR-007.
        // total=1, returned=1, hasMore=false, omittedCount=0, cursor=null.
        QueryFilters matching = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/db/**"));
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(matching), null);

        assertThat(response.data()).hasSize(1);
        PageInfo pageInfo = response.pageInfo();
        assertThat(pageInfo).as("legacy fast path must populate pageInfo").isNotNull();
        assertThat(pageInfo.total()).isEqualTo(1);
        assertThat(pageInfo.returned()).isEqualTo(1);
        assertThat(pageInfo.hasMore()).isFalse();
        assertThat(pageInfo.omittedCount()).isZero();
        assertThat(pageInfo.cursor()).isNull();
    }

    @Test
    void emptyPathFilterLegacyFastPathHasPopulatedPageInfo() {
        // F-4: even the no-filter fast path (SC-007) must return a real PageInfo.
        QueryFilters empty = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "db.table:ORDERS", null, null, controls().withQueryFilters(empty), null);

        assertThat(response.data()).hasSize(1);
        PageInfo pageInfo = response.pageInfo();
        assertThat(pageInfo).as("legacy fast path (no filter) must populate pageInfo").isNotNull();
        assertThat(pageInfo.total()).isEqualTo(1);
        assertThat(pageInfo.returned()).isEqualTo(1);
        assertThat(pageInfo.hasMore()).isFalse();
        assertThat(pageInfo.omittedCount()).isZero();
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
