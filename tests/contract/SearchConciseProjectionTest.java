package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T008 / FR-005, FR-006, SC-003): CONCISE projection for {@code search_artifacts}.
 * Concise OMITS the verbose {@code explanation}/{@code matchedFields}/{@code matchedTokens} keys at the
 * serialized surface (I3: key-absence, not empty values) while RETAINING every load-bearing field; it
 * does NOT change the ordered ids/ranks/scores/pageInfo counts; and its byteEstimate is strictly less
 * than FULL.
 */
class SearchConciseProjectionTest {

    private static RetrievalService serviceWith(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            artifacts.add(artifact(String.format("java.class:Order%03d", i)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    private static RetrievalControls controls(DetailLevel projection) {
        return new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of(), projection);
    }

    @Test
    void concisePayloadOmitsVerboseKeysButRetainsEveryLoadBearingField() {
        RetrievalService service = serviceWith(3);
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.STANDARD));

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");

        assertThat(data).isNotEmpty();
        for (Map<String, Object> entry : data) {
            // dropped verbose keys are ABSENT (not present-but-empty).
            assertThat(entry).doesNotContainKeys("explanation", "matchedFields", "matchedTokens");
            // 130: compact ArtifactRef — artifactId (==id) and the flat sourceLocation string are
            // dropped; qualifiedName is omitted here (== id-suffix, Rule 2a). The remaining fields
            // are load-bearing and always present.
            assertThat(entry).containsKeys("id", "name", "rank", "score",
                    "matchPhase", "evidenceAvailable", "confidence");
            assertThat(entry).doesNotContainKeys("artifactId", "sourceLocation");
            assertThat((String) entry.get("id")).isNotBlank();
            assertThat((String) entry.get("confidence")).isNotBlank();
            // Feature 127: location is ALWAYS present (C1); for in-memory results it is UNKNOWN/NONE
            // with the line keys OMITTED (not present-with-null) — assert exact values + key absence.
            assertThat(entry).containsKey("location");
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> loc = (java.util.Map<String, Object>) entry.get("location");
            assertThat(loc).isNotNull();
            assertThat(loc.get("rangePrecision")).isEqualTo("UNKNOWN");
            assertThat(loc.get("coordinateSource")).isEqualTo("NONE");
            assertThat(loc).doesNotContainKey("startLine");
            assertThat(loc).doesNotContainKey("endLine");
        }
        // response-level evidence/diagnostics/follow-ups/pageInfo RETAINED.
        assertThat(payload).containsKeys("diagnostics", "followupHandles", "responseConfidence", "pageInfo");
    }

    @Test
    void fullPayloadKeepsVerboseKeys() {
        RetrievalService service = serviceWith(3);
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.FULL));

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");

        assertThat(data).isNotEmpty();
        assertThat(data.get(0)).containsKeys("explanation", "matchedFields", "matchedTokens");
    }

    @Test
    void conciseAndFullShareIdenticalOrderedIdsRanksScoresAndPageInfoCounts() {
        RetrievalService service = serviceWith(25);
        AgentNavigationResponse<RankedResult> full =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.FULL));
        AgentNavigationResponse<RankedResult> concise =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.STANDARD));

        assertThat(concise.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(full.data().stream().map(RankedResult::artifactId).toList());
        assertThat(concise.data()).extracting(RankedResult::rank)
                .containsExactlyElementsOf(full.data().stream().map(RankedResult::rank).toList());
        assertThat(concise.data()).extracting(RankedResult::score)
                .containsExactlyElementsOf(full.data().stream().map(RankedResult::score).toList());

        PageInfo fullInfo = full.pageInfo();
        PageInfo conciseInfo = concise.pageInfo();
        assertThat(conciseInfo.total()).isEqualTo(fullInfo.total());
        assertThat(conciseInfo.returned()).isEqualTo(fullInfo.returned());
        assertThat(conciseInfo.hasMore()).isEqualTo(fullInfo.hasMore());
        assertThat(conciseInfo.omittedCount()).isEqualTo(fullInfo.omittedCount());
    }

    @Test
    void conciseByteEstimateIsStrictlyLessThanFull() {
        RetrievalService service = serviceWith(5);
        AgentNavigationResponse<RankedResult> full =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.FULL));
        AgentNavigationResponse<RankedResult> concise =
                service.searchArtifactsForAgent("Order", null, null, controls(DetailLevel.STANDARD));

        assertThat(concise.pageInfo().byteEstimate()).isLessThan(full.pageInfo().byteEstimate());
        assertThat(concise.pageInfo().tokenEstimate()).isLessThanOrEqualTo(full.pageInfo().tokenEstimate());
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
