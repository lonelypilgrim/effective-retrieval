package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T006a / TG1, TG2, C1): the BYTE-SKIP branch of {@code search_artifacts}'s tool-class
 * {@code omittedCount}. When the byte budget drops the first cursor-reachable item, that single item is
 * PERMANENTLY skipped ({@code nextOffset = offset + 1}); it is DROPPED (surfaced via
 * {@code RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY}), NOT counted as cursor-retrievable, so
 * {@code omittedCount = total − nextOffset} and {@code hasMore = nextOffset < total}.
 */
class SearchByteSkipOmittedCountTest {

    private static RetrievalService serviceWith(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            artifacts.add(artifact(String.format("java.class:Order%03d", i)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    /**
     * Fixture for TG1: item 0 ("java.class:Order000") has a 4000-char name so its single-item structural
     * byte cost alone exceeds the chosen budget, while items 1..9 are tiny. The search cursor is
     * fingerprint-bound to the controls (incl. maxResponseSize), so the replay MUST reuse the SAME
     * controls; with item 0 skipped, the remaining 9 tiny items fit in the budget on replay.
     */
    private static RetrievalService serviceWithOneOversizedFirstItem() {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(oversized("java.class:Order000", "Order000" + "x".repeat(4000)));
        for (int i = 1; i < 10; i++) {
            artifacts.add(artifact(String.format("java.class:Order%03d", i)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    // Budget fits the 9 tiny items (≈ 2 + 9·~196 ≈ 1766) but NOT the 4000-char item 0.
    private static final int SKIP_BUDGET = 2_400;

    @Test
    void oversizedFirstItemIsDroppedReturnedZeroAndOmittedCountExcludesIt() {
        RetrievalService service = serviceWithOneOversizedFirstItem();
        RetrievalControls budget = new RetrievalControls(0.0, 20, SKIP_BUDGET, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("Order", null, null, budget);

        PageInfo info = page.pageInfo();
        assertThat(info.total()).isEqualTo(10);
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isTrue();
        // nextOffset = 1 (item 0 permanently skipped) ⇒ omittedCount = 10 − 1 = 9, NOT total − returned (= 10).
        assertThat(info.omittedCount()).isEqualTo(9);
        assertThat(info.omittedCount()).isNotEqualTo(info.total() - info.returned());
        assertThat(info.cursor()).isNotNull();
        assertThat(page.diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    @Test
    void replayingTheSkipCursorReturnsTheNonSkippedRemainderWithNoDoubleCount() {
        RetrievalService service = serviceWithOneOversizedFirstItem();
        RetrievalControls budget = new RetrievalControls(0.0, 20, SKIP_BUDGET, 8, 8, 200, true, Set.of(), Set.of());
        AgentNavigationResponse<RankedResult> first = service.searchArtifactsForAgent("Order", null, null, budget);
        String skipCursor = first.pageInfo().cursor();

        // Same controls (cursor is fingerprint-bound); items 1..9 fit in the budget on replay.
        AgentNavigationResponse<RankedResult> replay =
                service.searchArtifactsForAgent("Order", null, null, budget, skipCursor);

        PageInfo info = replay.pageInfo();
        assertThat(info.returned()).isEqualTo(9);
        assertThat(info.total()).isEqualTo(10);
        assertThat(info.omittedCount()).isZero();
        assertThat(info.hasMore()).isFalse();
        // The skipped item 0 is NOT in the replay (it was permanently dropped).
        assertThat(replay.data()).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:Order000")
                .hasSize(9);
    }

    @Test
    void withinPageByteDropAdvancesOffsetWithoutDoubleCounting() {
        // TG2: budget allows SOME but not all of a within-maxResults page. With 6 matching items, maxResults=6
        // but a budget that fits only ~2 items, the page returns a partial set and the cursor/omittedCount
        // reflect the advanced offset (returned + offset), counted once.
        RetrievalService service = serviceWith(6);
        // one item ≈ 2 + (19+8+8+17+phase+expl) + 96 ≈ 196 bytes; budget 450 fits ~2 items, not all 6.
        RetrievalControls budget = new RetrievalControls(0.0, 6, 450, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("Order", null, null, budget);

        PageInfo info = page.pageInfo();
        assertThat(info.total()).isEqualTo(6);
        assertThat(info.returned()).isGreaterThan(0).isLessThan(6);
        assertThat(info.hasMore()).isTrue();
        // omittedCount = total − nextOffset = total − returned (no item skipped on a partial keep).
        assertThat(info.omittedCount()).isEqualTo(info.total() - info.returned());
        assertThat(info.returned() + info.omittedCount()).isEqualTo(info.total());
        assertThat(page.diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }

    private static Artifact oversized(String id, String hugeName) {
        Evidence evidence = new Evidence("test", "src/Order000.java", 1, 1, "Order000", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", hugeName, hugeName, "summary", hugeName + " Order",
                "src/Order000.java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
