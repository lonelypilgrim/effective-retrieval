package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 533 (FR-008, FR-009, contracts/search-state.md): where the degraded keys go in a search payload. They are
 * inserted immediately after {@code generationId}, the field they qualify, and nowhere else. A payload that names no
 * generation is not generation-backed and is returned as it came. {@code SearchDegradedStateTest} covers the served
 * tools over real fixtures. This test pins the placement rule itself.
 */
class DegradedSearchStateTest {

    private static RetrievalStatus status(String freshness, String... codes) {
        List<Diagnostic> diagnostics = new java.util.ArrayList<>();
        for (String code : codes) {
            diagnostics.add(new Diagnostic(code, DiagnosticSeverity.WARN, "m", List.of(), null, List.of(), "a", "g",
                    "p", Map.of()));
        }
        return new RetrievalStatus("gen-a", "gen-g", freshness, diagnostics);
    }

    private static Map<String, Object> payload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", List.of());
        payload.put("generationId", "gen-a");
        payload.put("pageInfo", Map.of());
        return payload;
    }

    @Test
    void theStateAndCausesFollowTheGenerationIdAndNothingElseMoves() {
        Map<String, Object> decorated = DegradedSearchState.decorate(payload(),
                status("INVALID", "unrelated.warning", IndexDiagnosticCodes.COVERAGE_VIOLATION));

        assertThat(decorated.keySet()).containsExactly("data", "generationId", "freshness", "degradedCauses",
                "pageInfo");
        assertThat(decorated).containsEntry("freshness", "INVALID")
                .containsEntry("degradedCauses", List.of(IndexDiagnosticCodes.COVERAGE_VIOLATION));
    }

    @Test
    void aDegradedStatusWithNoRecordedCauseNamesTheGap() {
        Map<String, Object> decorated = DegradedSearchState.decorate(payload(), status("PARTIAL"));

        assertThat(decorated).containsEntry("degradedCauses",
                List.of(IndexDiagnosticCodes.DEGRADED_CAUSE_UNRECORDED));
    }

    @Test
    void aPayloadWithoutAGenerationIsReturnedAsItCame() {
        Map<String, Object> plain = new LinkedHashMap<>(Map.of("hits", List.of()));

        assertThat(DegradedSearchState.decorate(plain, status("INVALID", IndexDiagnosticCodes.COVERAGE_VIOLATION)))
                .isSameAs(plain);
        assertThat(DegradedSearchState.decorate(null, status("INVALID"))).isNull();
    }

    @Test
    void cleanStaleAndFailedStatusesLeaveThePayloadInstanceUntouched() {
        for (String freshness : List.of("FRESH", "STALE", "FAILED", "INCOMPATIBLE")) {
            Map<String, Object> payload = payload();
            assertThat(DegradedSearchState.decorate(payload, status(freshness, IndexDiagnosticCodes.COVERAGE_VIOLATION)))
                    .as(freshness).isSameAs(payload);
        }
        Map<String, Object> payload = payload();
        assertThat(DegradedSearchState.decorate(payload, null)).isSameAs(payload);
    }
}
