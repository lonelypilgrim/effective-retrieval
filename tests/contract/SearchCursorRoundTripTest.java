package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T007 / FR-009, edge cases): {@code search_artifacts} cursor round-trip correctness and
 * the generation-bound stale-cursor rejection. Page 1's {@code pageInfo.cursor} replays to page 2 with
 * NO overlap and NO drop (union = full ordered set). A cursor minted under generation G is REJECTED with
 * the stable {@code STALE_CURSOR} diagnostic and reset to offset 0 when the index advances to G′
 * (search IS generation-bound — contrast TG3 for impact).
 */
class SearchCursorRoundTripTest {

    private static RetrievalService serviceWith(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            artifacts.add(artifact(String.format("java.class:Order%03d", i)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());
    }

    @Test
    void cursorReplayYieldsNonOverlappingRemainderWithStableOrderAndNoDrop() {
        RetrievalService service = serviceWith(25);
        RetrievalControls controls = controls(20);

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("Order", null, null, controls);
        AgentNavigationResponse<RankedResult> page2 =
                service.searchArtifactsForAgent("Order", null, null, controls, page1.pageInfo().cursor());

        List<String> page1Ids = page1.data().stream().map(RankedResult::artifactId).toList();
        List<String> page2Ids = page2.data().stream().map(RankedResult::artifactId).toList();

        assertThat(page1Ids).hasSize(20);
        assertThat(page2Ids).hasSize(5);
        assertThat(page1Ids).doesNotContainAnyElementsOf(page2Ids);
        // union = the full ordered set, 25 distinct ids in stable ascending order
        List<String> union = new ArrayList<>(page1Ids);
        union.addAll(page2Ids);
        assertThat(union).hasSize(25).doesNotHaveDuplicates();
        assertThat(union).isSorted();
        assertThat(page2.pageInfo().hasMore()).isFalse();
        assertThat(page2.pageInfo().cursor()).isNull();
    }

    @Test
    void staleCursorFromADifferentGenerationIsRejectedAndResetToOffsetZero() {
        RetrievalService service = serviceWith(25);
        RetrievalControls controls = controls(20);
        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("Order", null, null, controls);

        // Forge a cursor with the SAME offset/fingerprint but a DIFFERENT generation id.
        SearchCursor real = SearchCursorCodec.decode(page1.pageInfo().cursor()).orElseThrow();
        String staleCursor = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                "some-other-generation", real.parameterFingerprint(), real.offset()));

        AgentNavigationResponse<RankedResult> stale =
                service.searchArtifactsForAgent("Order", null, null, controls, staleCursor);

        // Reset to offset 0: the same first page comes back, with the stale diagnostic surfaced.
        assertThat(stale.diagnostics()).contains("search.stale_cursor");
        assertThat(stale.data().stream().map(RankedResult::artifactId).toList())
                .isEqualTo(page1.data().stream().map(RankedResult::artifactId).toList());
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
