package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 093 (FR-001, FR-002, FR-005, FR-009, FR-010 / TQ-006 T1/T3/T7/T8/T9): the opt-in per-row
 * {@code rankExplanation} object + the BM25-tier {@code bm25FalsePositiveRisk} flag, assembled by the
 * shared {@link SearchArtifactsTool#toPayload(AgentNavigationResponse, DetailLevel, boolean)} from
 * existing deterministic {@link RankedResult} fields.
 *
 * <p>Covers: per-tier {@code matchTier}/{@code exactIdMatch} (EXACT/PROBE/CONTENT/BM25); the advisory
 * flag positive + negatives (absent on non-BM25 rows; false on BM25 rows in an anchored page; mixed
 * CONTENT+BM25 page flags only BM25 and agrees with {@code diagnostics()}); the DEFAULT-OFF serialized
 * golden on a small AND a ≥8-row page (bytes + key order); determinism; and the ≥8-row hoist-interaction
 * lossless reconstruction.
 */
class SearchRankExplanationTest {

    private static final String BM25_RISK = "retrieval.bm25_false_positive_risk";

    // ───────────────────────── per-tier matchTier / exactIdMatch (T-per-tier, SC-001) ─────────────────────────

    @Test
    void exactTierReportsExactIdMatchTrue() {
        Map<String, Object> exp = explanationOfFirst(responseOf(List.of()), row("a", MatchPhase.EXACT, Confidence.EXACT));
        assertThat(exp.get("matchTier")).isEqualTo("EXACT");
        assertThat(exp.get("exactIdMatch")).isEqualTo(true);
        assertThat(exp.get("confidence")).isEqualTo("EXACT");
        // FR-009: no BM25-specific field fabricated on a non-BM25 row.
        assertThat(exp).doesNotContainKey("bm25FalsePositiveRisk");
    }

    @Test
    void probeTierReportsExactIdMatchFalseWithNameFields() {
        RankedResult r = new RankedResult("java.class:OrderService", "java.class:OrderService", "OrderService",
                "com.acme.OrderService", MatchPhase.PROBE, 1, 0.7, List.of("name", "qualifiedName"),
                "src/O.java", true, "Name probe match", Confidence.INFERRED, List.of("order"));
        Map<String, Object> exp = explanationOfFirst(responseOf(List.of()), r);
        assertThat(exp.get("matchTier")).isEqualTo("PROBE");
        assertThat(exp.get("exactIdMatch")).isEqualTo(false);
        assertThat(exp.get("matchedFields")).isEqualTo(List.of("name", "qualifiedName"));
        assertThat(exp).doesNotContainKey("bm25FalsePositiveRisk");
    }

    @Test
    void contentTierReportsContentNoBm25Field() {
        Map<String, Object> exp = explanationOfFirst(responseOf(List.of()),
                row("liquibase.changeset:x", MatchPhase.CONTENT, Confidence.INFERRED));
        assertThat(exp.get("matchTier")).isEqualTo("CONTENT");
        assertThat(exp.get("exactIdMatch")).isEqualTo(false);
        assertThat(exp).doesNotContainKey("bm25FalsePositiveRisk");
    }

    @Test
    void graphTierHasNoBm25FieldAndNotExactIdMatch() {
        Map<String, Object> exp = explanationOfFirst(responseOf(List.of()),
                row("java.method:x#m()", MatchPhase.GRAPH, Confidence.INFERRED));
        assertThat(exp.get("matchTier")).isEqualTo("GRAPH");
        assertThat(exp.get("exactIdMatch")).isEqualTo(false);
        assertThat(exp).doesNotContainKey("bm25FalsePositiveRisk");
    }

    // ───────────────────────── bm25FalsePositiveRisk: positive + negatives (T3/T9, FR-002/FR-009, SC-003) ────────

    @Test
    void bm25RowInNoAnchorPageFlagsRiskTrueAndAgreesWithDiagnostics() {
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(BM25_RISK),
                row("java.class:Foo", MatchPhase.BM25, Confidence.HEURISTIC));
        Map<String, Object> exp = explanationOfFirst(resp, null);
        assertThat(exp.get("matchTier")).isEqualTo("BM25");
        assertThat(exp.get("bm25FalsePositiveRisk")).isEqualTo(true);
        assertThat(exp.get("confidence")).isEqualTo("HEURISTIC");
        assertThat(resp.diagnostics().contains(BM25_RISK)).isTrue();
    }

    @Test
    void bm25RowInAnchoredPageFlagsRiskFalse() {
        // No bm25 advisory in diagnostics ⇒ the page has an identity anchor ⇒ risk false (not absent).
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of("retrieval.no_results"),
                row("java.class:Foo", MatchPhase.BM25, Confidence.HEURISTIC));
        Map<String, Object> exp = explanationOfFirst(resp, null);
        assertThat(exp).containsKey("bm25FalsePositiveRisk");
        assertThat(exp.get("bm25FalsePositiveRisk")).isEqualTo(false);
    }

    @Test
    void mixedContentAndBm25PageFlagsOnlyBm25Rows() {
        RankedResult content = row("liquibase.changeset:x", 1, MatchPhase.CONTENT, Confidence.INFERRED);
        RankedResult bm25 = row("java.class:Foo", 2, MatchPhase.BM25, Confidence.HEURISTIC);
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(BM25_RISK), content, bm25);

        List<Map<String, Object>> data = dataOf(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true));
        Map<String, Object> contentExp = nested(data.get(0));
        Map<String, Object> bm25Exp = nested(data.get(1));

        assertThat(contentExp).doesNotContainKey("bm25FalsePositiveRisk");
        assertThat(bm25Exp.get("bm25FalsePositiveRisk")).isEqualTo(true);
        // agreement with the page-level advisory (single source of truth).
        assertThat(resp.diagnostics().contains(BM25_RISK)).isTrue();
    }

    // ───────────────────────── default-OFF serialized golden, small + ≥8-row (T1/T8, FR-003, SC-002) ───────────

    @Test
    void defaultOffSerializedBytesIdenticalOnSmallPage() {
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(),
                row("java.class:A", 1, MatchPhase.EXACT, Confidence.EXACT),
                row("java.class:B", 2, MatchPhase.PROBE, Confidence.INFERRED));
        String pre093 = ResponseJson.toJson(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL));
        String offOverload = ResponseJson.toJson(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, false));
        assertThat(offOverload)
                .as("flag-off payload must be byte+key-order identical to pre-093")
                .isEqualTo(pre093);
        assertThat(offOverload).doesNotContain("rankExplanation");
    }

    @Test
    void defaultOffSerializedBytesIdenticalOnEightPlusRowPage() {
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(row("java.class:C" + i, i, MatchPhase.EXACT, Confidence.EXACT));
        }
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(), rows.toArray(RankedResult[]::new));
        String pre093 = ResponseJson.toJson(SearchArtifactsTool.toPayload(resp, DetailLevel.STANDARD));
        String offOverload = ResponseJson.toJson(SearchArtifactsTool.toPayload(resp, DetailLevel.STANDARD, false));
        assertThat(offOverload)
                .as("flag-off ≥8-row payload must not change hoist or key order")
                .isEqualTo(pre093);
        assertThat(offOverload).doesNotContain("rankExplanation");
    }

    // ───────────────────────── flag-on key presence (FR-003/FR-008) ─────────────────────────

    @Test
    void flagOnAddsRankExplanationKeyPerRow() {
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(),
                row("java.class:A", 1, MatchPhase.EXACT, Confidence.EXACT));
        List<Map<String, Object>> data = dataOf(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true));
        assertThat(data.get(0)).containsKey("rankExplanation");
    }

    // ───────────────────────── determinism (FR-005, SC-004) ─────────────────────────

    @Test
    void sameResponseTwiceYieldsIdenticalStableTuple() {
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(BM25_RISK),
                row("java.class:A", 1, MatchPhase.EXACT, Confidence.EXACT),
                row("java.class:B", 2, MatchPhase.BM25, Confidence.HEURISTIC));
        List<Map<String, Object>> first = dataOf(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true));
        List<Map<String, Object>> second = dataOf(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true));
        assertThat(stableTuples(first)).isEqualTo(stableTuples(second));
    }

    // ───────────────────────── ≥8-row hoist-interaction lossless reconstruction (T7, FR-010) ─────────────────────

    @Test
    void eightPlusRowConstantExplanationHoistsAtomicallyAndReconstructsLosslessly() {
        // 10 homogeneous EXACT rows ⇒ the constant rankExplanation object hoists into dataDefaults.
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(row("java.class:H" + i, i, MatchPhase.EXACT, Confidence.EXACT));
        }
        AgentNavigationResponse<RankedResult> resp = responseOf(List.of(), rows.toArray(RankedResult[]::new));
        Map<String, Object> payload = SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true);

        @SuppressWarnings("unchecked")
        Map<String, Object> compacted =
                (Map<String, Object>) ResponseJson.compact(payload);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hoistedRows = (List<Map<String, Object>>) compacted.get("data");
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) compacted.get("dataDefaults");

        assertThat(defaults).as("constant rankExplanation must hoist atomically").containsKey("rankExplanation");
        // The nested object is gone from each row (relocated, not duplicated).
        assertThat(hoistedRows.get(0)).doesNotContainKey("rankExplanation");

        // Lossless merge-back {...defaults, ...row} reconstructs the per-row explanation for every row.
        @SuppressWarnings("unchecked")
        Map<String, Object> hoistedExp = (Map<String, Object>) defaults.get("rankExplanation");
        assertThat(hoistedExp.get("matchTier")).isEqualTo("EXACT");
        assertThat(hoistedExp.get("exactIdMatch")).isEqualTo(true);
        for (Map<String, Object> hoistedRow : hoistedRows) {
            Map<String, Object> reconstructed = new LinkedHashMap<>(defaults);
            reconstructed.putAll(hoistedRow);
            assertThat(reconstructed.get("rankExplanation")).isEqualTo(hoistedExp);
        }
    }

    // ───────────────────────── helpers ─────────────────────────

    private static Map<String, Object> explanationOfFirst(AgentNavigationResponse<RankedResult> respWithRows,
                                                           RankedResult overrideRow) {
        AgentNavigationResponse<RankedResult> resp = overrideRow == null
                ? respWithRows
                : responseOf(respWithRows.diagnostics(), overrideRow);
        return nested(dataOf(SearchArtifactsTool.toPayload(resp, DetailLevel.FULL, true)).get(0));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nested(Map<String, Object> row) {
        return (Map<String, Object>) row.get("rankExplanation");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> dataOf(Map<String, Object> payload) {
        return (List<Map<String, Object>>) payload.get("data");
    }

    private static List<String> stableTuples(List<Map<String, Object>> data) {
        List<String> tuples = new ArrayList<>();
        for (Map<String, Object> row : data) {
            Map<String, Object> exp = nested(row);
            tuples.add(row.get("id") + "|" + row.get("rank") + "|" + exp.get("matchTier")
                    + "|" + exp.get("exactIdMatch") + "|" + exp.get("confidence"));
        }
        return tuples;
    }

    private static RankedResult row(String id, MatchPhase phase, Confidence confidence) {
        return row(id, 1, phase, confidence);
    }

    private static RankedResult row(String id, int rank, MatchPhase phase, Confidence confidence) {
        return new RankedResult(id, id, id, "", phase, rank, phase == MatchPhase.EXACT ? 1.0 : 0.5,
                List.of("name"), "src/F.java", true, "match", confidence, List.of("tok"));
    }

    private static AgentNavigationResponse<RankedResult> responseOf(List<String> diagnostics, RankedResult... rows) {
        List<RankedResult> data = List.of(rows);
        List<String> ids = data.stream().map(RankedResult::artifactId).toList();
        return new AgentNavigationResponse<>("gen-093", data, data.size() + " result(s)",
                ids, false, 512, null, diagnostics,
                ResponseConfidenceCalculator.fromRankedResults(data));
    }
}
