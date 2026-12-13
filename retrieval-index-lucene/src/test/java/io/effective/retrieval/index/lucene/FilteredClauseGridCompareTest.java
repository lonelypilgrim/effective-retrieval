package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 388 (T021, FR-005/FR-008b, SC-002/SC-003): every cell of the filter-combination grid,
 * held to the base-tree capture.
 *
 * <p>A cell the base accepted must be identical — ids, scores, phases, matched fields and tokens,
 * and the bounds list — because for such a query the new code path is the old one (C13). A cell the
 * base refused must now answer, carry the refusing site's re-cap code, and reconcile its records
 * (C11). Both halves are asserted on every cell; a sampled subset would be a grid with holes.
 */
class FilteredClauseGridCompareTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> capturedCells() throws IOException {
        try (InputStream in = FilteredClauseGridCompareTest.class
                .getResourceAsStream(FilteredClauseGridCaptureTest.RESOURCE)) {
            assertThat(in).isNotNull();
            Map<String, Object> doc = new ObjectMapper().readValue(in, Map.class);
            assertThat(doc.get("base")).isEqualTo(FilteredClauseGridCaptureTest.BASE);
            return (Map<String, Map<String, Object>>) doc.get("cells");
        }
    }

    @Test
    void noCellRefusesAndEveryCellMatchesItsCapture() throws IOException {
        Map<String, Map<String, Object>> captured = capturedCells();
        assertThat(captured).hasSize(FilteredClauseGridCaptureTest.CELLS);
        int accepted = 0;
        int recovered = 0;
        for (FilteredClauseGrid.Cell cell : FilteredClauseGrid.cells()) {
            Map<String, Object> head = captured.get(cell.key());
            assertThat(head).as("captured cell %s", cell.key()).isNotNull();
            FilteredClauseGrid.Outcome now = FilteredClauseGrid.run(cell);
            assertThat(now.refused()).as("cell %s must not refuse", cell.key()).isFalse();
            if (Boolean.TRUE.equals(head.get("refused"))) {
                recovered++;
                assertThat(now.bounds()).as("cell %s exact records", cell.key())
                        .isEqualTo(expectedBounds(cell, captured));
                assertReconciles(cell, now.bounds());
                assertThat(now.rows()).as("cell %s answers with rows", cell.key()).isNotEmpty();
            } else {
                accepted++;
                assertThat(now.rows()).as("cell %s rows", cell.key()).isEqualTo(head.get("rows"));
                assertThat(now.bounds()).as("cell %s bounds", cell.key()).isEqualTo(head.get("bounds"));
            }
        }
        // The capture contains the defect and the untouched population both, or this test proves
        // only one half.
        assertThat(recovered).isEqualTo(31);
        assertThat(accepted).isEqualTo(19);
    }

    /**
     * The exact record list a recovered cell must carry, from a test-side model of the MEASURED
     * arithmetic (measurement/lucene-rewrite-cells.txt): the engine inlines a flat site's clauses beside
     * the parent's {@code parent} filter clauses, so the largest accepted prefix is what leaves the
     * ceiling unexceeded. The identifier probe's conjunction (497) is not inlined; see its own model below. Production never computes this; it asks the engine. Two independent
     * derivations agreeing is the evidence. The records of the sites this feature does not touch
     * (presence gate, join) are taken from the same token count's unfiltered capture, which is the
     * cell the base accepted.
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> expectedBounds(FilteredClauseGrid.Cell cell,
            Map<String, Map<String, Object>> captured) {
        int ceiling = QueryShapeBounds.clauseCeiling();
        int parent = cell.filters() + (cell.module() ? 1 : 0);
        int tokens = cell.tokens();
        List<Map<String, Object>> expected = new java.util.ArrayList<>();
        // Records appear in the order the sites run: probe, content, then the text tier.
        if (tokens == 1_200) {
            int probeCap = ceiling - 4;                       // four fixed clauses beside the domain core
            expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED, probeCap, tokens - probeCap));
            // Feature 497: the domain-core wildcards are one nested conjunction, which rewrite does not
            // inline beside the parent's filters (a pure disjunction it does). The refusal therefore
            // comes from the engine's leaf count, which admits ceiling + 1 leaves: the four fixed
            // clauses, the prefix and the parent's clauses. Before 497 the flat disjunction was inlined
            // and the inlined builder refused at ceiling + 1 clauses, so k was one lower.
            int k = Math.min(probeCap, ceiling + 1 - 4 - parent);
            if (k < probeCap) {
                expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED, k, probeCap - k));
            }
            expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED, ceiling, tokens - ceiling));
            int kc = ceiling - parent;
            if (kc < ceiling) {
                expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED, kc, ceiling - kc));
            }
            // The 385 records this feature does not touch, from the unfiltered capture of this token count.
            List<Map<String, Object>> unfiltered = (List<Map<String, Object>>) captured
                    .get(new FilteredClauseGrid.Cell(tokens, 0, false).key()).get("bounds");
            for (Map<String, Object> b : unfiltered) {
                String reason = (String) b.get("reason");
                if (reason.equals(SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED)
                        || reason.equals(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED)) {
                    expected.add(b);
                }
            }
        }
        int perToken = QueryShapeBounds.CLAUSES_PER_ISSUED_TOKEN;
        int textCap = ceiling / perToken;
        int after = Math.min(tokens, textCap);
        if (tokens > textCap) {
            expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED, textCap, tokens - textCap));
        }
        if (after * perToken + parent > ceiling) {
            int k = (ceiling - parent) / perToken;
            expected.add(record(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, k, after - k));
        }
        return expected;
    }

    private static Map<String, Object> record(String reason, int retained, int dropped) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("reason", reason);
        m.put("retained", retained);
        m.put("dropped", dropped);
        return m;
    }

    /** C11 per site: construction record retained + dropped = issued; re-cap retained + dropped = construction retained (or issued). */
    private static void assertReconciles(FilteredClauseGrid.Cell cell, List<Map<String, Object>> bounds) {
        reconcile(cell, bounds, SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, cell.tokens());
        reconcile(cell, bounds, SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED, cell.tokens());
        reconcile(cell, bounds, SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED, cell.tokens());
    }

    private static void reconcile(FilteredClauseGrid.Cell cell, List<Map<String, Object>> bounds,
            String constructionCode, String reCapCode, int issued) {
        Map<String, Object> construction = find(bounds, constructionCode);
        Map<String, Object> reCap = find(bounds, reCapCode);
        int afterConstruction = issued;
        if (construction != null) {
            assertThat((int) construction.get("retained") + (int) construction.get("dropped"))
                    .as("cell %s %s", cell.key(), constructionCode).isEqualTo(issued);
            afterConstruction = (int) construction.get("retained");
        }
        if (reCap != null) {
            assertThat((int) reCap.get("dropped")).isGreaterThanOrEqualTo(1);
            assertThat((int) reCap.get("retained") + (int) reCap.get("dropped"))
                    .as("cell %s %s", cell.key(), reCapCode).isEqualTo(afterConstruction);
        }
    }

    private static Map<String, Object> find(List<Map<String, Object>> bounds, String code) {
        return bounds.stream().filter(b -> code.equals(b.get("reason"))).findFirst().orElse(null);
    }
}
