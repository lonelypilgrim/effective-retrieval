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
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T006 / FR-001, FR-002, FR-008, TG4): the unified {@link PageInfo} envelope on
 * {@code search_artifacts} for the NORMALLY-SIZED cases (no byte-skip): over-limit, at-limit (TG4),
 * limit+1, and empty. {@code omittedCount = total − nextOffset}; with no skipped item nextOffset ==
 * returned, so omittedCount == total − returned here. Cursor is present iff {@code hasMore}.
 */
class SearchPageInfoShapeTest {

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
        // generous byte budget so the count cap (not the byte cap) bounds the page
        return new RetrievalControls(0.0, maxResults, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());
    }

    @Test
    void overLimitReportsTotalReturnedHasMoreOmittedCountAndCursor() {
        RetrievalService service = serviceWith(25);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("Order", null, null, controls(20));

        PageInfo info = response.pageInfo();
        assertThat(info).isNotNull();
        assertThat(info.total()).isEqualTo(25);
        assertThat(info.returned()).isEqualTo(20);
        assertThat(info.hasMore()).isTrue();
        assertThat(info.omittedCount()).isEqualTo(5);
        assertThat(info.cursor()).isNotNull();
        assertThat(info.cursor()).isEqualTo(response.continuation().cursor());
        // Feature 179: the single default is now STANDARD (the legacy CONCISE effective default), so
        // byteEstimate is the exact CONCISE structural estimate of the returned page.
        assertThat(info.byteEstimate()).isEqualTo(ResponseEstimator.conciseSearchBytes(response.data()));
        assertThat(info.tokenEstimate()).isEqualTo(ResponseEstimator.tokens(info.byteEstimate()));
    }

    @Test
    void atLimitHasNoCursorNoMoreAndNoTruncationDiagnostic() {
        // TG4: total == maxResults exactly.
        RetrievalService service = serviceWith(20);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("Order", null, null, controls(20));

        PageInfo info = response.pageInfo();
        assertThat(info.total()).isEqualTo(20);
        assertThat(info.returned()).isEqualTo(20);
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(response.continuation()).isNull();
        assertThat(response.diagnostics()).doesNotContain("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        assertThat(response.truncated()).isFalse();
    }

    @Test
    void limitPlusOneReturnsCapWithOneOmittedAndAResumableCursor() {
        RetrievalService service = serviceWith(21);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("Order", null, null, controls(20));

        PageInfo info = response.pageInfo();
        assertThat(info.total()).isEqualTo(21);
        assertThat(info.returned()).isEqualTo(20);
        assertThat(info.hasMore()).isTrue();
        assertThat(info.omittedCount()).isEqualTo(1);
        assertThat(info.cursor()).isNotNull();
    }

    @Test
    void emptyResultIsAWellFormedZeroEnvelope() {
        RetrievalService service = serviceWith(5);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("ZZZ_no_match_token", null, null, controls(20));

        PageInfo info = response.pageInfo();
        assertThat(info.total()).isZero();
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(info.byteEstimate()).isEqualTo(2);
        assertThat(info.tokenEstimate()).isEqualTo(1);
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
