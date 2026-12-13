package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 446 (SCH-11, US2/FR-005): the replay contract the served docs now describe, executed.
 *
 * <p>Replaying the ORIGINAL filtered request with the returned cursor advances to the exact next slice.
 * Sending only what {@code followupQuery} names (the query and the cursor, without the request's
 * kind and module) restarts at page one with {@code search.cursor_parameter_mismatch}. That second half
 * is the failure the docs warn about, shown to be real. These cases pass at HEAD on purpose: they pin
 * existing behaviour (SC-002); the feature's change is the guidance.
 */
class RetrievalServiceSearchContinuationReplayTest {
    private static final String QUERY = "OrderService";
    private static final String KIND = "java.class";
    private static final String MODULE = "orders";
    private static final String MISMATCH = "search.cursor_parameter_mismatch";
    private static final int PAGE = 20;

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void setUp() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int index = 1; index <= 30; index++) {
            artifacts.add(artifact("java.class", "OrderService" + String.format("%03d", index), index));
        }
        for (int index = 1; index <= 10; index++) {
            artifacts.add(artifact("java.method", "OrderServiceHandle" + String.format("%03d", index), 100 + index));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-446");
        service = new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    @Test
    void theFixtureMakesTheKindFilterExcludeRowsAndPageOneHasMore() {
        List<RankedResult> unfiltered = service.searchArtifactsForAgent(QUERY, null, null, controls(100), null).data();
        AgentNavigationResponse<RankedResult> first = filteredFirstPage();

        assertThat(unfiltered).as("the unfiltered query ranks rows the kind filter removes")
                .anyMatch(row -> row.artifactId().startsWith("java.method:"));
        assertThat(first.data()).allMatch(row -> row.artifactId().startsWith("java.class:"));
        assertThat(first.data()).hasSize(PAGE);
        assertThat(first.continuation()).isNotNull();
        assertThat(first.continuation().hasMore()).isTrue();
    }

    @Test
    void replayingTheOriginalRequestWithTheCursorAdvancesToTheExactNextSlice() {
        AgentNavigationResponse<RankedResult> first = filteredFirstPage();
        List<String> all = ids(service.searchArtifactsForAgent(QUERY, KIND, MODULE, controls(60), null));

        AgentNavigationResponse<RankedResult> second = service.searchArtifactsForAgent(QUERY, KIND, MODULE,
                controls(PAGE), first.continuation().cursor());

        assertThat(all).hasSize(30);
        assertThat(ids(first)).containsExactlyElementsOf(all.subList(0, PAGE));
        assertThat(ids(second)).containsExactlyElementsOf(all.subList(PAGE, 30));
        assertThat(second.diagnostics()).doesNotContain(MISMATCH);
    }

    @Test
    void sendingOnlyWhatFollowupQueryNamesRestartsAtPageOneWithMismatch() {
        AgentNavigationResponse<RankedResult> first = filteredFirstPage();
        List<String> ownFirstPage = ids(service.searchArtifactsForAgent(QUERY, null, null, controls(PAGE), null));

        AgentNavigationResponse<RankedResult> literal = service.searchArtifactsForAgent(QUERY, null, null,
                controls(PAGE), first.continuation().cursor());

        assertThat(literal.diagnostics()).contains(MISMATCH);
        assertThat(ids(literal)).as("offset 0 of the literal request's own ordered list")
                .containsExactlyElementsOf(ownFirstPage);
    }

    @Test
    void followupQueryBytesAreUnchanged() {
        assertThat(filteredFirstPage().continuation().followupQuery())
                .isEqualTo("search 'OrderService' --cursor <pageInfo.cursor>");
    }

    private AgentNavigationResponse<RankedResult> filteredFirstPage() {
        return service.searchArtifactsForAgent(QUERY, KIND, MODULE, controls(PAGE), null);
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> page) {
        return page.data().stream().map(RankedResult::artifactId).toList();
    }

    private static Artifact artifact(String kind, String name, int line) {
        Evidence evidence = new Evidence("replay-test", "src/" + name, line, line, "class " + name,
                "fixture", Confidence.EXACT);
        return new Artifact(kind + ":com.example." + name, kind, MODULE, name, "com.example." + name,
                "summary " + name, "OrderService " + name, evidence.sourcePath() + ":L" + line, Map.of(),
                "replay-test", "generation-446", List.of(evidence));
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 262144, 8, 8, 200, true, Set.of(), Set.of());
    }
}
