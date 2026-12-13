package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (T019a, plan D7): the canonical member key order, pinned verbatim, and checked against
 * the order {@code toPayload} actually emits so a new row key cannot be added without placing it here.
 */
class CanonicalMemberKeyOrderTest {

    @Test
    void theOrderIsThePlansD7ListVerbatim() {
        assertThat(GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER).containsExactly(
                "id", "name", "qualifiedName", "kind", "module", "moduleSource", "location", "confidence",
                "matchPhase", "rank", "score", "evidenceAvailable",
                "contentMatchRole", "matchedTable", "contentSourceStatus",
                "matchedFields", "explanation", "matchedTokens",
                "rankExplanation",
                "members", "omittedMemberCount", "memberFollowupHandle",
                "seedSubjectId");
        assertThat(GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER).doesNotHaveDuplicates();
    }

    @Test
    void everyKeyAFullFlatRowEmitsIsListedAndInListedOrder() {
        // A FULL-detail row: emits the presentation keys, which a STANDARD row omits.
        Map<String, Object> payload = SearchArtifactsTool.toPayload(
                singleRowResponse(), DetailLevel.FULL);
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) payload.get("data")).get(0);
        List<String> emitted = new ArrayList<>(row.keySet());
        assertThat(GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER).containsAll(emitted);
        List<String> canonicalSubsequence = GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER.stream()
                .filter(emitted::contains).toList();
        assertThat(emitted).as("toPayload emits row keys in the canonical order")
                .containsExactlyElementsOf(canonicalSubsequence);
        assertThat(emitted).as("non-vacuity: the FULL row carries the presentation keys")
                .contains("matchedFields", "explanation", "matchedTokens", "location", "evidenceAvailable");
    }

    private static AgentNavigationResponse<RankedResult> singleRowResponse() {
        RankedResult r = new RankedResult("java.class:OrderService", "java.class:OrderService", "OrderService",
                "com.acme.OrderService", MatchPhase.EXACT, 1, 1.0, List.of("name"),
                "src/O.java", true, "Exact match", Confidence.EXACT, List.of("order"));
        return new AgentNavigationResponse<>("gen-407-order", List.of(r), "1 result(s)",
                List.of(r.artifactId()), false, 256, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
    }
}
