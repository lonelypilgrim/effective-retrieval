package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 387 — the row-carrying branch of {@link McpResponseTruncator}, asserted through the
 * truncator API on payloads shaped exactly like the pages {@code search_artifacts} and
 * {@code structural_search} hand the gateway ({@link RowCarryingPages}).
 *
 * <p>Every case here is RED on the merge base {@code 7003217a9}: there the map branch sheds envelope
 * keys from the tail and wraps the survivors in {@code McpBoundedToolResponse}, so the served object
 * is not a {@code Map}, carries no top-level {@code data}, and reports shed KEYS as
 * {@code droppedResults}.
 */
class McpResponseTruncatorRowCarryingTest {

    private static final McpResponseSizer SIZER = new McpResponseSizer();
    private final McpResponseTruncator truncator = new McpResponseTruncator(SIZER);

    private static PluginToolDescriptor search() {
        return new SearchArtifactsTool().descriptor();
    }

    private static PluginToolDescriptor bounded(String name, int bound) {
        return MaddSeamTestSupport.descriptor(name, bound);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> served(Object enforced) {
        assertThat(enforced).as("a bounded row-carrying page is served as the page map, not a wrapper")
                .isInstanceOf(Map.class);
        return (Map<String, Object>) enforced;
    }

    static McpTruncationMetadata truncation(Map<String, Object> served) {
        Object t = served.get("truncation");
        assertThat(t).as("truncation record").isInstanceOf(McpTruncationMetadata.class);
        return (McpTruncationMetadata) t;
    }

    // ------------------------------------------------------------------ US1 (T006)

    @Test
    @DisplayName("an over-bound search page is served in place: data = the leading prefix, page keys kept, no result")
    void servesTheLeadingPrefixInPlace() {
        Map<String, Object> page = RowCarryingPages.search(100, 800);
        List<Map<String, Object>> rows = RowCarryingPages.rowsOf(page);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        List<?> data = (List<?>) served.get("data");
        int k = data.size();
        assertThat(k).as("at least one row fits beside the reserved envelope at 65,536").isGreaterThan(0);
        assertThat(k).isLessThan(100);
        assertThat(data).isEqualTo(rows.subList(0, k));
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(truncation(served).droppedResults()).isEqualTo(100 - k);
        assertThat(served).doesNotContainKey("result");
        List<String> expectedKeys = new ArrayList<>(page.keySet());
        expectedKeys.add("truncation");
        expectedKeys.add("followUpHints");
        assertThat(new ArrayList<>(served.keySet())).isEqualTo(expectedKeys);
        assertThat(served.get("generationId")).isEqualTo(RowCarryingPages.GENERATION);
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(search().maxResponseSize());
    }

    @Test
    @DisplayName("a row-carrying page that fits is the same object, not a copy")
    void aPageThatFitsIsTheSameObject() {
        Map<String, Object> page = RowCarryingPages.search(5, 20);
        assertThat(truncator.enforce(search(), page)).isSameAs(page);
    }

    @Test
    @DisplayName("the structural_search shape takes the same branch")
    void structuralSearchShapeIsServedInPlace() {
        Map<String, Object> page = RowCarryingPages.structural(100, 800);
        List<Map<String, Object>> rows = RowCarryingPages.rowsOf(page);

        Map<String, Object> served = served(truncator.enforce(bounded("structural_search", 16_384), page));

        List<?> data = (List<?>) served.get("data");
        assertThat(data.size()).isBetween(1, 99);
        assertThat(data).isEqualTo(rows.subList(0, data.size()));
        assertThat(truncation(served).droppedResults()).isEqualTo(100 - data.size());
        assertThat(served).doesNotContainKey("result");
    }

    @Test
    @DisplayName("the traverse shape (third row-carrying producer) takes the same branch: prefix of paths, no pageInfo")
    void traverseShapeIsServedInPlace() {
        Map<String, Object> page = RowCarryingPages.traverse(60, 1_200);
        List<Map<String, Object>> paths = RowCarryingPages.rowsOf(page);

        Map<String, Object> served = served(truncator.enforce(bounded("traverse", 16_384), page));

        List<?> data = (List<?>) served.get("data");
        assertThat(data.size()).isBetween(1, 59);
        assertThat(data).isEqualTo(paths.subList(0, data.size()));
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(truncation(served).droppedResults()).isEqualTo(60 - data.size());
        assertThat(served).doesNotContainKey("result").doesNotContainKey("pageInfo").doesNotContainKey("continuation");
        List<String> expectedKeys = new ArrayList<>(page.keySet());
        expectedKeys.add("truncation");
        expectedKeys.add("followUpHints");
        assertThat(new ArrayList<>(served.keySet())).isEqualTo(expectedKeys);
        McpFollowUpHint hint = (McpFollowUpHint) ((List<?>) served.get("followUpHints")).get(0);
        assertThat(hint.targetTool()).isEqualTo("traverse");
        assertThat(hint.suggestedParameters()).containsEntry("maxResults", data.size());
    }

    @Test
    @DisplayName("a producer that omits truncated / diagnostics still gets both on its bounded page")
    void producerWithoutTruncatedOrDiagnosticsStillGetsBoth() {
        Map<String, Object> page = RowCarryingPages.search(100, 800);
        page.remove("truncated");
        page.remove("diagnostics");

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(served.get("diagnostics")).isEqualTo(List.of("retrieval.response_truncated"));
        assertThat(((List<?>) served.get("data")).size()).isBetween(1, 99);
    }

    @Test
    @DisplayName("FR-006: when the K = 1 object fits, one row is served even if the K = 0 object (longer hint) would not")
    void oneRowIsServedWheneverTheOneRowObjectFits() {
        // Tiny rows compact to a few dozen bytes; the K = 0 object carries ~75 more bytes of hint
        // than the K = 1 object. A bound placed exactly at the K = 1 object's size must serve one
        // row with response_too_large, never envelope_too_large.
        // Rows of ~11 compacted bytes each — smaller than the ~75-byte hint difference — are what
        // open the window; the fixture's rows (~85 bytes) do not, so the page is built here. Forty of
        // them, so the UNTRUNCATED page (40 rows) still exceeds a bound that the K = 1 object (one row
        // plus the ~350-byte truncation record and hint) fits: 39 × 11 > 350.
        Map<String, Object> page = RowCarryingPages.search(0, 0);
        List<Map<String, Object>> tiny = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "r" + i);
            tiny.add(row);
        }
        page.put("data", tiny);
        List<?> rows = tiny;
        McpResponseSizer.SizeEstimate original = SIZER.estimate(page);
        int probeBound = 4_096;
        PluginToolDescriptor probe = bounded("search_artifacts", probeBound);
        Map<String, Object> oneRow = truncator.servedPage(probe, page, rows, 1, original, "response_too_large");
        int oneRowBytes = SIZER.estimateUtf8Bytes(oneRow);
        Map<String, Object> zeroRow = truncator.servedPage(probe, page, rows, 0, original, "first_item_too_large");
        assertThat(SIZER.estimateUtf8Bytes(zeroRow)).as("the premise: K = 0 is the larger object").isGreaterThan(oneRowBytes);

        Map<String, Object> served = served(truncator.enforce(bounded("search_artifacts", oneRowBytes), page));

        assertThat(SIZER.estimateUtf8Bytes(page)).as("the premise: the whole page does not fit").isGreaterThan(oneRowBytes);
        assertThat((List<?>) served.get("data")).hasSize(1);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
        assertThat(truncation(served).droppedResults()).isEqualTo(39);
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(oneRowBytes);
    }

    @Test
    @DisplayName("an order-less pageInfo stays canonicalizable after reconciliation")
    void orderLessPageInfoStaysCanonicalizable() {
        Map<String, Object> page = RowCarryingPages.search(100, 800);
        page.put("pageInfo", new java.util.HashMap<>(RowCarryingPages.pageInfo(100)));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(served.get("pageInfo")).isNotInstanceOf(LinkedHashMap.class);
        assertThat(new ArrayList<>(((Map<?, ?>) served.get("pageInfo")).keySet()))
                .isEqualTo(List.of("byteEstimate", "cursor", "hasMore", "omittedCount", "returned", "tokenEstimate", "total"));
    }

    // ------------------------------------------------------------------ US1 (T007)

    @Test
    @DisplayName("K sweep: data.size() + droppedResults == N, exact prefix, within bound — on every cell")
    void kSweepHoldsTheRowCountInvariant() {
        int[] ns = {1, 2, 10, 50, 100, 400};
        int[] paddings = {50, 500, 4_000};
        int[] bounds = {2_048, 8_192, 65_536};
        int zeroRowCells = 0;
        for (int n : ns) {
            for (int padding : paddings) {
                for (int bound : bounds) {
                    Map<String, Object> page = RowCarryingPages.search(n, padding);
                    List<Map<String, Object>> rows = RowCarryingPages.rowsOf(page);
                    Object enforced = truncator.enforce(bounded("search_artifacts", bound), page);
                    if (enforced == page) {
                        continue; // fits: the untouched path, pinned elsewhere
                    }
                    String cell = "(N=" + n + ", padding=" + padding + ", bound=" + bound + ")";
                    Map<String, Object> served = served(enforced);
                    List<?> data = served.containsKey("data") ? (List<?>) served.get("data") : List.of();
                    int k = data.size();
                    int dropped = truncation(served).droppedResults();
                    assertThat(k + dropped).as("row-count invariant " + cell).isEqualTo(n);
                    assertThat(data).as("exact prefix " + cell).isEqualTo(rows.subList(0, k));
                    assertThat(SIZER.estimateUtf8Bytes(served)).as("fits " + cell).isLessThanOrEqualTo(bound);
                    if (k == 0) {
                        zeroRowCells++;
                    }
                }
            }
        }
        // The grid deliberately contains K = 0 cells (4,000-byte rows at a 2,048 bound); the invariant
        // above was asserted on each of them, so the zero-row stub is exercised, not assumed.
        assertThat(zeroRowCells).as("K = 0 cells present in the sweep").isGreaterThanOrEqualTo(6);
    }

    @Test
    @DisplayName("K sweep on the structural_search shape")
    void kSweepHoldsOnTheStructuralShape() {
        for (int n : new int[] {10, 100}) {
            for (int bound : new int[] {2_048, 8_192, 65_536}) {
                Map<String, Object> page = RowCarryingPages.structural(n, 500);
                Object enforced = truncator.enforce(bounded("structural_search", bound), page);
                if (enforced == page) {
                    continue;
                }
                Map<String, Object> served = served(enforced);
                List<?> data = served.containsKey("data") ? (List<?>) served.get("data") : List.of();
                assertThat(data.size() + truncation(served).droppedResults())
                        .as("(N=" + n + ", bound=" + bound + ")").isEqualTo(n);
                assertThat(data).isEqualTo(RowCarryingPages.rowsOf(page).subList(0, data.size()));
                assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(bound);
            }
        }
    }

    // ------------------------------------------------------------------ US2 (T017)

    @Test
    @DisplayName("reason is response_too_large iff at least one row was served, across a bound sweep")
    void reasonIsResponseTooLargeIffAtLeastOneRowServed() {
        int reservedBytes = SIZER.estimateUtf8Bytes(
                served(truncator.enforce(bounded("search_artifacts", 4_096), RowCarryingPages.search(20, 1_500))));
        int[] bounds = {600, 900, reservedBytes, reservedBytes + 400, 4_096, 8_192, 16_384, 65_536};
        int servedStates = 0;
        int zeroStates = 0;
        for (int bound : bounds) {
            Map<String, Object> page = RowCarryingPages.search(20, 1_500);
            Object enforced = truncator.enforce(bounded("search_artifacts", bound), page);
            if (enforced == page) {
                continue;
            }
            Map<String, Object> served = served(enforced);
            int k = served.containsKey("data") ? ((List<?>) served.get("data")).size() : 0;
            String reason = truncation(served).reason();
            if (k >= 1) {
                assertThat(reason).as("bound " + bound + " served " + k).isEqualTo("response_too_large");
                servedStates++;
            } else {
                assertThat(reason).as("bound " + bound + " served none")
                        .isIn("first_item_too_large", "envelope_too_large");
                zeroStates++;
            }
        }
        assertThat(servedStates).isGreaterThanOrEqualTo(2);
        assertThat(zeroStates).isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("first_item_too_large when the first row fits ALONE but not beside the reserved envelope (packing priority)")
    void firstItemTooLargeWhenTheRowFitsAloneButNotBesideTheReservedEnvelope() {
        // A heavy envelope (~58 KB) that fits the 65,536 bound by itself, plus ONE 8 KB row that also
        // fits by itself — together they do not. Feature 387's FR-001 packs the envelope first, so the
        // row is withheld; a regression that packed rows first and shed envelope keys would serve the
        // row and drop the envelope, and this case would go red.
        //
        // FEATURE 394 SUPERSEDED HALF OF THAT, deliberately and exactly once. This case used to make
        // the envelope heavy with `refinementHints`, and 394 sheds precisely that key rather than lose
        // every row — so on the old fixture the row IS served and the hints ARE dropped, by design
        // (spec premise 9, contract C8). 387's rule "the envelope is packed before the rows" is now
        // "the envelope MINUS the one sheddable advisory field is packed before the rows".
        //
        // The weight therefore moves to `summary`, which the shed cannot remove, and the assertions
        // below are unchanged — including `refinementHints` still PRESENT on the served object, which
        // is what keeps this a packing-priority test rather than a shed test. It is green before and
        // after 394.
        Map<String, Object> page = RowCarryingPages.searchHeavySummary(1, 8_000, 58_000);
        int rowAlone = SIZER.estimateUtf8Bytes(RowCarryingPages.rowsOf(page).get(0));
        assertThat(rowAlone).isLessThan(search().maxResponseSize());

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat((List<?>) served.get("data")).isEmpty();
        assertThat(truncation(served).reason()).isEqualTo("first_item_too_large");
        assertThat(truncation(served).droppedResults()).isEqualTo(1);
        assertThat(served).containsKey("refinementHints").containsKey("pageInfo");
        assertThat(((Map<?, ?>) served.get("pageInfo")).get("returned")).isEqualTo(0);
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(search().maxResponseSize());
        assertThat(SIZER.estimateUtf8Bytes(served) + rowAlone).isGreaterThan(search().maxResponseSize());
    }

    @Test
    @DisplayName("first_item_too_large: the envelope fits, the first row does not — data empty, dropped = N, pageInfo kept")
    void firstItemTooLargeWhenTheEnvelopeFitsAndTheFirstRowDoesNot() {
        Map<String, Object> page = RowCarryingPages.search(1, 70_000);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat((List<?>) served.get("data")).isEmpty();
        McpTruncationMetadata t = truncation(served);
        assertThat(t.reason()).isEqualTo("first_item_too_large");
        assertThat(t.droppedResults()).isEqualTo(1);
        assertThat(served).containsKey("pageInfo");
        assertThat(served).doesNotContainKey("result");
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(search().maxResponseSize());
    }

    // ------------------------------------------------------------------ US2 (T018)

    @Test
    @DisplayName("envelope_too_large is EXACTLY the minimal survivor set, in order")
    void envelopeTooLargeIsExactlyTheMinimalSurvivorSet() {
        // Feature 394: heavy in `summary`, a key the advisory-hint shed cannot remove. Fixtured on an
        // oversized `refinementHints` this page now serves its five rows, which is 394's whole point;
        // the envelope_too_large branch it is here to pin needs an envelope that genuinely cannot fit.
        Map<String, Object> page = RowCarryingPages.searchHeavySummary(5, 40, 70_000);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(new ArrayList<>(served.keySet()))
                .isEqualTo(List.of("truncated", "generationId", "truncation", "diagnostics", "followUpHints"));
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(served.get("generationId")).isEqualTo(RowCarryingPages.GENERATION);
        McpTruncationMetadata t = truncation(served);
        assertThat(t.reason()).isEqualTo("envelope_too_large");
        assertThat(t.droppedResults()).isEqualTo(5);
        List<Object> diagnostics = new ArrayList<>((List<?>) served.get("diagnostics"));
        assertThat(diagnostics).containsExactly("retrieval.ok", "retrieval.response_truncated");
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(search().maxResponseSize());
    }

    @Test
    @DisplayName("envelope_too_large sheds followUpHints, then diagnostics, and never truncated/generationId/truncation")
    void envelopeTooLargeShedsHintsThenDiagnosticsAndNeverGenerationIdOrTruncation() {
        Map<String, Object> page = RowCarryingPages.search(5, 40, "h".repeat(70_000));
        List<String> full = List.of("truncated", "generationId", "truncation", "diagnostics", "followUpHints");

        Map<String, Object> at300 = served(truncator.enforce(bounded("search_artifacts", 300), page));
        List<String> keys = new ArrayList<>(at300.keySet());

        assertThat(keys).isEqualTo(full.subList(0, keys.size()));
        assertThat(keys).containsAll(List.of("truncated", "generationId", "truncation"));
        assertThat(keys.size()).isLessThan(full.size());
        assertThat(truncation(at300).reason()).isEqualTo("envelope_too_large");
        assertThat(truncation(at300).droppedResults()).isEqualTo(5);
        assertThat(SIZER.estimateUtf8Bytes(at300)).isLessThanOrEqualTo(300);
    }

    // ------------------------------------------------------------------ US3 (T024)

    @Test
    @DisplayName("pageInfo is reconciled to what was served: returned = K, hasMore = true, cursor = null; the rest untouched")
    void pageInfoIsReconciledToWhatWasServed() {
        Map<String, Object> page = RowCarryingPages.search(100, 800);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        int k = ((List<?>) served.get("data")).size();
        @SuppressWarnings("unchecked")
        Map<String, Object> info = (Map<String, Object>) served.get("pageInfo");
        assertThat(info.get("returned")).isEqualTo(k);
        assertThat(info.get("hasMore")).isEqualTo(true);
        assertThat(info.get("cursor")).isNull();
        assertThat(info).containsEntry("total", 100).containsEntry("omittedCount", 0)
                .containsEntry("byteEstimate", 1).containsEntry("tokenEstimate", 1);
        assertThat(new ArrayList<>(info.keySet())).isEqualTo(
                List.of("total", "returned", "hasMore", "omittedCount", "cursor", "byteEstimate", "tokenEstimate"));
        // The input pageInfo is not mutated: the served block is a copy.
        assertThat(RowCarryingPages.pageInfo(100).get("returned")).isEqualTo(100);
        assertThat(((Map<?, ?>) page.get("pageInfo")).get("returned")).isEqualTo(100);
    }

    @Test
    @DisplayName("first_item_too_large: pageInfo.returned is 0")
    void pageInfoReturnedIsZeroWhenNoRowIsServed() {
        Map<String, Object> served = served(truncator.enforce(search(), RowCarryingPages.search(1, 70_000)));
        assertThat(((Map<?, ?>) served.get("pageInfo")).get("returned")).isEqualTo(0);
        assertThat(((Map<?, ?>) served.get("pageInfo")).get("hasMore")).isEqualTo(true);
    }

    @Test
    @DisplayName("the continuation is withheld when rows were withheld")
    void continuationIsWithheld() {
        Map<String, Object> served = served(truncator.enforce(search(), RowCarryingPages.search(100, 800)));
        assertThat(served).containsKey("continuation");
        assertThat(served.get("continuation")).isNull();
    }

    @Test
    @DisplayName("followupHandles is left as emitted: an empty list stays empty, a non-derivable list survives verbatim")
    void followupHandlesLeftAsEmitted() {
        Map<String, Object> derivable = RowCarryingPages.search(100, 800);
        derivable.put("followupHandles", List.of());
        assertThat(served(truncator.enforce(search(), derivable)).get("followupHandles")).isEqualTo(List.of());

        Map<String, Object> reordered = RowCarryingPages.search(100, 800);
        List<String> handles = List.of("java.class:com.example.Row5", "java.class:com.example.Row1");
        reordered.put("followupHandles", handles);
        assertThat(served(truncator.enforce(search(), reordered)).get("followupHandles")).isEqualTo(handles);
    }

    // ------------------------------------------------------------------ US3 (T025)

    @Test
    @DisplayName("the ADJUST_BOUNDS hint proposes the served page size and targets the bounded tool")
    void hintProposesTheServedPageSize() {
        for (PluginToolDescriptor descriptor : List.of(search(), bounded("structural_search", 16_384))) {
            Map<String, Object> page = "structural_search".equals(descriptor.name())
                    ? RowCarryingPages.structural(100, 800) : RowCarryingPages.search(100, 800);
            Map<String, Object> served = served(truncator.enforce(descriptor, page));
            int k = ((List<?>) served.get("data")).size();
            List<?> hints = (List<?>) served.get("followUpHints");
            assertThat(hints).hasSize(1);
            McpFollowUpHint hint = (McpFollowUpHint) hints.get(0);
            assertThat(hint.type()).isEqualTo("ADJUST_BOUNDS");
            assertThat(hint.targetTool()).isEqualTo(descriptor.name());
            assertThat(hint.suggestedParameters()).containsEntry("maxResults", k).containsEntry("max_results", k);
            assertThat(hint.suggestedParameters()).doesNotContainKey("detailLevel");
            assertThat(hint.followupHandle()).isEqualTo("fh_mcp_response_truncated");
        }
    }

    @Test
    @DisplayName("at zero rows the hint never proposes zero: maxResults 1 + detailLevel standard, reason names the state")
    void hintAtZeroRowsNeverProposesZero() {
        Map<String, Object> firstRow = served(truncator.enforce(search(), RowCarryingPages.search(1, 70_000)));
        McpFollowUpHint h1 = (McpFollowUpHint) ((List<?>) firstRow.get("followUpHints")).get(0);
        assertThat(h1.suggestedParameters()).containsEntry("maxResults", 1).containsEntry("max_results", 1)
                .containsEntry("detailLevel", "standard");
        assertThat(h1.reason()).contains("first_item_too_large");

        // Feature 394: same reason as above — `summary` is not sheddable, `refinementHints` is.
        Map<String, Object> envelope = served(truncator.enforce(search(), RowCarryingPages.searchHeavySummary(5, 40, 70_000)));
        McpFollowUpHint h2 = (McpFollowUpHint) ((List<?>) envelope.get("followUpHints")).get(0);
        assertThat(h2.suggestedParameters()).containsEntry("maxResults", 1).containsEntry("detailLevel", "standard");
        assertThat(h2.reason()).contains("envelope_too_large");
    }

    // ------------------------------------------------------------------ US3 (T027)

    @Test
    @DisplayName("a prefix of a hoisted page re-hoists to the identical dataDefaults, and no served row carries a hoisted key")
    void hoistedDefaultsSurviveAPrefix() throws Exception {
        Map<String, Object> page = RowCarryingPages.search(100, 800);
        com.fasterxml.jackson.databind.JsonNode original = McpEntrypointFixture.JSON.readTree(
                io.effective.retrieval.core.runtime.output.ResponseJson.toJson(RowCarryingPages.search(100, 800)));
        com.fasterxml.jackson.databind.JsonNode bounded = McpEntrypointFixture.JSON.readTree(
                io.effective.retrieval.core.runtime.output.ResponseJson.toJson(truncator.enforce(search(), page)));

        assertThat(original.path("dataDefaults").isObject()).as("the fixture has hoistable constants").isTrue();
        assertThat(original.path("dataDefaults").size()).isGreaterThanOrEqualTo(3);
        assertThat(bounded.path("dataDefaults")).isEqualTo(original.path("dataDefaults"));
        bounded.path("data").forEach(row -> {
            assertThat(row.has("kind")).isFalse();
            assertThat(row.has("module")).isFalse();
            assertThat(row.has("coordinateSource")).isFalse();
        });
    }
}
