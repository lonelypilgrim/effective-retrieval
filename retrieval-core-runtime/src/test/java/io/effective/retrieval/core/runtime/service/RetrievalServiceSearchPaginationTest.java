package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalServiceSearchPaginationTest {
    @TempDir
    Path projectRoot;

    @Test
    void cursorReturnsExactNextRankedSliceWithoutDuplicatesOrGaps() {
        RetrievalService service = service(artifacts(5, "generation-020"));
        RetrievalControls controls = controls(2, 32768);

        AgentNavigationResponse<RankedResult> first = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls, null);
        AgentNavigationResponse<RankedResult> second = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls, first.continuation().cursor());
        AgentNavigationResponse<RankedResult> all = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(10, 32768), null);

        assertThat(first.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001", "java.class:com.example.OrderService002");
        assertThat(first.data()).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(first.continuation()).isNotNull();
        assertThat(first.continuation().offset()).isEqualTo(2);
        assertThat(first.continuation().cursor()).doesNotContain("OrderService");

        assertThat(second.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService003", "java.class:com.example.OrderService004");
        assertThat(second.data()).extracting(RankedResult::rank).containsExactly(3, 4);
        assertThat(second.continuation()).isNotNull();
        assertThat(second.continuation().offset()).isEqualTo(4);

        assertThat(first.data()).extracting(RankedResult::artifactId)
                .doesNotContainAnyElementsOf(second.data().stream().map(RankedResult::artifactId).toList());
        assertThat(all.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService001",
                "java.class:com.example.OrderService002",
                "java.class:com.example.OrderService003",
                "java.class:com.example.OrderService004",
                "java.class:com.example.OrderService005");
    }

    @Test
    void zeroResultSearchReturnsNoCursor() {
        RetrievalService service = service(artifacts(3, "generation-020"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("InvoiceController",
                "java.class", "orders", controls(2, 32768), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.continuation()).isNull();
        assertThat(response.truncated()).isFalse();
    }

    @Test
    void cursorWalkMatchesSingleLargeRetrievalForOneHundredResults() {
        RetrievalService service = service(artifacts(100, "generation-020"));
        List<String> paged = new ArrayList<>();
        String cursor = null;

        do {
            AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("OrderService",
                    "java.class", "orders", controls(7, 32768), cursor);
            paged.addAll(page.data().stream().map(RankedResult::artifactId).toList());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
        } while (cursor != null);

        // 127 review I2: the single retrieval must have enough byte budget to return all 100 results
        // (the per-entry estimate now correctly counts the structured location, incl. line digits, so the
        // old 32768 budget no longer fits 100 — the cursor walk below uses small pages that always fit).
        AgentNavigationResponse<RankedResult> all = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(120, 131072), null);

        assertThat(paged).hasSize(100);
        assertThat(paged).containsExactlyElementsOf(all.data().stream().map(RankedResult::artifactId).toList());
    }

    @Test
    void continuationFollowupNamesCanonicalPageInfoCursor() {
        // Feature 131 (FR-007/US2): the continuation follow-up guidance names pageInfo.cursor as the
        // canonical value to pass back — a SYMBOLIC pointer that does NOT re-embed the cursor value (which
        // would re-introduce the duplicate that 130 FR-020 removed).
        RetrievalService service = service(artifacts(5, "generation-020"));

        AgentNavigationResponse<RankedResult> first = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768), null);

        assertThat(first.continuation()).isNotNull();
        assertThat(first.continuation().followupQuery())
                .as("follow-up guidance points the agent at the canonical pageInfo.cursor")
                .contains("pageInfo.cursor");
        // The symbolic pointer must NOT inline the actual cursor value (no re-duplication).
        assertThat(first.continuation().followupQuery())
                .doesNotContain(first.continuation().cursor());
    }

    @Test
    void cursorWalkSurvivesPerPageVaryingPageWindow() {
        // Feature 131 (FR-001/002, SC-001): walk every page while CHANGING the page window (maxResults +
        // maxResponseSize) on each request. Because those page-window controls are no longer in the cursor
        // fingerprint, each replay keeps the same ordered list and advances; the walk reconstructs the full
        // ranked list with no duplicates or gaps. Pre-131 this looped on page 1 (the cursor minted under one
        // budget mismatched the next request's different budget). The guard counter bounds a regressed loop.
        RetrievalService service = service(artifacts(40, "generation-020"));
        List<String> paged = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            // Alternate BOTH page-window controls every page so no two consecutive replays share a window.
            int maxResults = (guard % 2 == 0) ? 3 : 7;
            int maxResponseSize = (guard % 2 == 0) ? 16384 : 131072;
            AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("OrderService",
                    "java.class", "orders", controls(maxResults, maxResponseSize), cursor);
            assertThat(page.diagnostics())
                    .as("page-window-only change must not trip a cursor parameter mismatch")
                    .doesNotContain("search.cursor_parameter_mismatch");
            paged.addAll(page.data().stream().map(RankedResult::artifactId).toList());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
        } while (cursor != null && guard++ < 1000);

        AgentNavigationResponse<RankedResult> all = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(60, 262144), null);
        assertThat(paged).hasSize(40);
        assertThat(paged).containsExactlyElementsOf(all.data().stream().map(RankedResult::artifactId).toList());
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, artifacts.getFirst().generationId());
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private List<Artifact> artifacts(int count, String generationId) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            String suffix = String.format("%03d", index);
            String name = "OrderService" + suffix;
            Evidence evidence = new Evidence("pagination-test", "src/" + name, index, index,
                    "class " + name, "fixture", Confidence.EXACT);
            artifacts.add(new Artifact("java.class:com.example." + name, "java.class", "orders",
                    name, "com.example." + name, "summary " + name, "OrderService " + name,
                    evidence.sourcePath() + ":L" + index, Map.of(), "pagination-test", generationId,
                    List.of(evidence)));
        }
        return artifacts;
    }

    private RetrievalControls controls(int maxResults, int maxResponseSize) {
        return new RetrievalControls(0.0, maxResults, maxResponseSize, 8, 8, 200,
                true, Set.of(), Set.of());
    }
}
