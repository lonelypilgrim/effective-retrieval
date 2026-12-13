package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 297: renderer indentation for nested member child rows. */
class SearchResultsRendererRollupTest {

    @Test
    void rendersIndentedMembersAndTruncationLine() {
        RankedResult child = new RankedResult("java.method:T#m1", "java.method:T#m1", "m1", "T#m1",
                MatchPhase.BM25, 2, 0.8, List.of(), "src", true, "child",
                Confidence.HEURISTIC, List.of(), "java.method", "api", null, null, null, null);
        RankedResult parent = new RankedResult("java.class:T", "java.class:T", "T", "T",
                MatchPhase.BM25, 1, 0.9, List.of(), "src", true, "parent",
                Confidence.HEURISTIC, List.of(), "java.class", "api", null, null, null, null)
                .withMembers(List.of(child), 3);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("gen-297",
                List.of(parent), "1 ranked result(s)", List.of(parent.artifactId()), false, 512, null,
                List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(parent)));

        String rendered = new SearchResultsRenderer(ResponseFormat.MARKDOWN).render(response);

        assertThat(rendered).contains("- members:")
                .contains("  - java.method:T#m1 rank=2 score=0.80")
                .contains("- omittedMemberCount=3")
                .contains("describe_artifact_structure on java.class:T");
    }
}
