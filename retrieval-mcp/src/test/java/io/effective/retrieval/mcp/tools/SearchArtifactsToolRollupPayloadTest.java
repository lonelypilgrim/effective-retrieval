package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 297: nested {@code members} payload on collapsed parent rows. */
class SearchArtifactsToolRollupPayloadTest {

    @Test
    void collapsedParentCarriesNestedMembersAndTruncationMetadata() {
        RankedResult child = new RankedResult("java.method:T#m1", "java.method:T#m1", "m1", "T#m1",
                MatchPhase.BM25, 2, 0.8, List.of("searchableText"), "src", true, "child",
                Confidence.HEURISTIC, List.of("m1"), "java.method", "api", null, null, null, null);
        RankedResult parent = new RankedResult("java.class:T", "java.class:T", "T", "T",
                MatchPhase.BM25, 1, 0.9, List.of("searchableText"), "src", true, "parent",
                Confidence.HEURISTIC, List.of("t"), "java.class", "api", null, null, null, null)
                .withMembers(List.of(child), 2);

        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("gen-297",
                List.of(parent), "1 ranked result(s)", List.of(parent.artifactId()), false, 512, null,
                List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(parent)));

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) payload.get("data")).getFirst();

        assertThat(row).containsKey("members");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> members = (List<Map<String, Object>>) row.get("members");
        assertThat(members).hasSize(1);
        assertThat(members.getFirst().get("id")).isEqualTo("java.method:T#m1");
        assertThat(row.get("omittedMemberCount")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> handle = (Map<String, Object>) row.get("memberFollowupHandle");
        assertThat(handle.get("kind")).isEqualTo("describe_artifact_structure");
        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) handle.get("params");
        assertThat(params.get("artifactId")).isEqualTo("java.class:T");
    }

    @Test
    void defaultRunOmitsMembersKey() {
        RankedResult flat = new RankedResult("java.class:T", "java.class:T", "T", "T",
                MatchPhase.BM25, 1, 0.9, List.of("searchableText"), "src", true, "parent",
                Confidence.HEURISTIC, List.of("t"), "java.class", "api", null, null, null, null);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("gen-297",
                List.of(flat), "1 ranked result(s)", List.of(flat.artifactId()), false, 512, null,
                List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(flat)));

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) payload.get("data")).getFirst();

        assertThat(row).doesNotContainKeys("members", "omittedMemberCount", "memberFollowupHandle");
    }
}
