package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 506 (US1-US3, FR-003..FR-009, T009/T011): {@code docSink} through the real {@code search_artifacts}
 * registration over the synthetic {@link DocSinkFixture} corpus. Control-off is always the merge base's own
 * bytes ({@link DocSinkMergeBaseBytesTest}), so every expectation below is derived from what the merge base
 * served, never from this build.
 */
class DocSinkServedTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private MaddSeamTestSupport seam;

    @BeforeEach
    void serve() {
        seam = DocSinkFixture.seam(projectRoot);
    }

    @Test
    void aMixedPageServesCodeFirstThenDocsWithTheGraphRowInPlace() throws Exception {
        JsonNode off = mergeBase("mixed");
        JsonNode on = on("mixed");

        assertThat(ids(off)).as("precondition: control-off leads with a doc row").containsExactly(
                "doc.section:docs/order-retry.md#backoff-tuning", "java.class:com.acme.order.BackoffPolicy",
                "java.method:com.acme.order.BackoffPolicy#nextDelay()", "doc.section:docs/order-retry.md#order-retry-policy",
                "doc.file:docs/order-retry.md", "java.method:com.acme.order.OrderRetryService#retryPayment()",
                "java.method:com.acme.order.OrderController#submit()");
        assertThat(ids(on)).containsExactly(
                "java.class:com.acme.order.BackoffPolicy", "java.method:com.acme.order.BackoffPolicy#nextDelay()",
                "java.method:com.acme.order.OrderRetryService#retryPayment()",
                "doc.section:docs/order-retry.md#backoff-tuning", "doc.section:docs/order-retry.md#order-retry-policy",
                "doc.file:docs/order-retry.md", "java.method:com.acme.order.OrderController#submit()");
        assertThat(ranks(on)).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(hint(on, "doc_sink.applied")).isEqualTo(Map.of("queryTerms", List.of("backoff"),
                "movedCount", 3, "docRowCount", 3, "firstCodeRankBefore", 2));
    }

    @Test
    void everyAppliedCaseIsControlOffsLexicalRowsStablyPartitionedWithEachRowUnchangedButItsRank() throws Exception {
        for (String name : List.of("mixed", "prose", "identifier", "no-graph", "trailing", "min-confidence", "anchor")) {
            JsonNode off = mergeBase(name);
            JsonNode on = on(name);

            assertThat(ids(on)).as(name).containsExactlyElementsOf(expectedSunk(off));
            assertThat(ranks(on)).as(name).containsExactlyElementsOf(ranks(off));
            Map<String, JsonNode> offById = byId(off);
            for (JsonNode row : rows(on)) {
                ObjectNode expected = ((ObjectNode) offById.get(row.path("id").asText())).deepCopy();
                expected.put("rank", row.path("rank").asInt());
                assertThat(row).as("%s row %s", name, row.path("id").asText()).isEqualTo(expected);
            }
            assertThat(codes(on)).as(name).containsOnlyOnce("doc_sink.applied").doesNotContain("doc_sink.not_applied");
            // FR-005: subject anchoring ran on control-off's order, so its code and hint are control-off's.
            assertThat(anchorCode(on)).as(name).isEqualTo(anchorCode(off));
            assertThat(hint(on, anchorCode(on))).as(name).isEqualTo(hint(off, anchorCode(off)));
            // The window, placement and tie-break ran on control-off's order, so their payloads are its.
            for (String code : List.of("appendix_window.applied", "appendix_placement.applied", "tie_break.applied")) {
                assertThat(hint(on, code)).as("%s %s", name, code).isEqualTo(hint(off, code));
            }
        }
    }

    @Test
    void theSinkRunsAfterSubjectAnchoringSoTheAnchorReportsControlOffsPromotion(@TempDir Path anchorRoot)
            throws Exception {
        MaddSeamTestSupport anchor = DocSinkFixture.anchorSeam(anchorRoot);
        for (String name : List.of("ledger", "ledger-long", "ledger-short")) {
            JsonNode off = mergeBase("anchor-" + name);
            JsonNode on = JSON.readTree(anchor.callText("search_artifacts",
                    with(DocSinkFixture.anchorPanel().get(name), Map.of("docSink", true))));

            assertThat(ids(on)).as(name).containsExactlyElementsOf(expectedSunk(off));
            assertThat(ranks(on)).as(name).containsExactlyElementsOf(ranks(off));
            assertThat(codes(on)).as(name).containsOnlyOnce("doc_sink.applied");
            // FR-005: anchoring ran on control-off's order. Had the sink run first, RetryLedger would already
            // lead and the anchor would report not_applied/already_leading instead of control-off's promotion.
            assertThat(anchorCode(on)).as(name).isEqualTo(anchorCode(off));
            assertThat(hint(on, anchorCode(on))).as(name).isEqualTo(hint(off, anchorCode(off)));
        }
        JsonNode off = mergeBase("anchor-ledger");
        assertThat(isDoc(rows(off).get(0))).as("precondition: control-off leads with a doc row").isTrue();
        assertThat(anchorCode(off)).as("precondition: the anchor promoted the named type").isEqualTo(
                "subject_anchor.applied");
        assertThat(ids(off).get(1)).isEqualTo("java.class:com.acme.order.RetryLedger");
    }

    @Test
    void graphRowsKeepTheirIdsAndPositionsUnderReservedBudgetPlacement() throws Exception {
        JsonNode off = mergeBase("small-page");
        JsonNode on = on("small-page");

        assertThat(phases(off)).as("precondition: reserved-budget put the GRAPH row on page 1")
                .containsExactly("PROBE", "GRAPH", "PROBE", "PROBE");
        // The GRAPH row holds index 1; the lexical slots are re-poured code-first and each row keeps its own
        // matchPhase, so the BM25 retryPayment row is pulled up past the docs into slot 4.
        assertThat(phases(on)).containsExactly("PROBE", "GRAPH", "PROBE", "BM25");
        assertThat(ids(on).get(1)).isEqualTo(ids(off).get(1));
        assertThat(ids(on)).containsExactly("java.class:com.acme.order.BackoffPolicy",
                "java.method:com.acme.order.OrderController#submit()",
                "java.method:com.acme.order.BackoffPolicy#nextDelay()",
                "java.method:com.acme.order.OrderRetryService#retryPayment()");
    }

    @Test
    void anAppliedCursorPagesTheSunkListAndMismatchesTheOtherModeBothWays() throws Exception {
        JsonNode offPage1 = mergeBase("small-page");
        JsonNode onPage1 = on("small-page");
        String onCursor = onPage1.path("pageInfo").path("cursor").asText();
        String offCursor = offPage1.path("pageInfo").path("cursor").asText();
        assertThat(onCursor).isNotBlank().isNotEqualTo(offCursor);

        List<String> served = new ArrayList<>(ids(onPage1));
        String cursor = onCursor;
        while (!cursor.isEmpty()) {
            JsonNode page = call(with(DocSinkFixture.panel().get("small-page"), Map.of("docSink", true, "cursor", cursor)));
            assertThat(codes(page)).doesNotContain("search.cursor_parameter_mismatch");
            served.addAll(ids(page));
            cursor = page.path("pageInfo").path("cursor").asText("");
        }
        JsonNode whole = call(with(DocSinkFixture.panel().get("small-page"), Map.of("docSink", true, "maxResults", 20)));
        assertThat(served).containsExactlyInAnyOrderElementsOf(ids(whole));
        assertThat(served).doesNotHaveDuplicates();

        JsonNode crossOff = call(with(DocSinkFixture.panel().get("small-page"), Map.of("cursor", onCursor)));
        JsonNode crossOn = call(with(DocSinkFixture.panel().get("small-page"), Map.of("docSink", true, "cursor", offCursor)));
        assertThat(codes(crossOff)).contains("search.cursor_parameter_mismatch");
        assertThat(codes(crossOn)).contains("search.cursor_parameter_mismatch");
    }

    @Test
    void everyPageIsCutFromTheSameSunkOrder() throws Exception {
        // US1 AS3: the pages of the applied request, concatenated, are control-off's whole list (same
        // maxResults, so the same placement) re-poured, not merely the same set of ids.
        List<JsonNode> offRows = allPages(DocSinkFixture.panel().get("small-page"));
        List<JsonNode> onRows = allPages(with(DocSinkFixture.panel().get("small-page"), Map.of("docSink", true)));

        assertThat(offRows.size()).as("precondition: several pages").isGreaterThan(3);
        assertThat(onRows.stream().map(r -> r.path("id").asText()).toList())
                .containsExactlyElementsOf(expectedSunk(offRows));
    }

    @Test
    void aNotAppliedCursorIsControlOffsCursorAndReplaysAcrossModesBothWays() throws Exception {
        // FR-008 / US2 AS5, through the read model's cursor chain (not only Outcome.cursorControls).
        for (String name : List.of("already-below", "code-only")) {
            Map<String, Object> offRequest = with(DocSinkFixture.panel().get(name), Map.of("maxResults", 1));
            Map<String, Object> onRequest = with(offRequest, Map.of("docSink", true));
            JsonNode off = call(offRequest);
            JsonNode on = call(onRequest);
            String offCursor = off.path("pageInfo").path("cursor").asText("");
            String onCursor = on.path("pageInfo").path("cursor").asText("");

            assertThat(codes(on)).as(name).contains("doc_sink.not_applied");
            assertThat(offCursor).as("precondition: %s has a second page", name).isNotBlank();
            assertThat(onCursor).as(name).isEqualTo(offCursor);
            JsonNode onWithOffCursor = call(with(onRequest, Map.of("cursor", offCursor)));
            JsonNode offWithOnCursor = call(with(offRequest, Map.of("cursor", onCursor)));
            assertThat(codes(onWithOffCursor)).as(name).doesNotContain("search.cursor_parameter_mismatch");
            assertThat(codes(offWithOnCursor)).as(name).doesNotContain("search.cursor_parameter_mismatch");
            assertThat(ids(onWithOffCursor)).as(name).isEqualTo(ids(offWithOnCursor)).isNotEmpty();
        }
    }

    @Test
    void aBlankQueryWithTheControlOnMintsNoTokenAndNoDiagnostic() throws Exception {
        Map<String, Object> off = with(DocSinkFixture.panel().get("blank"), Map.of("maxResults", 1));
        JsonNode on = call(with(off, Map.of("docSink", true)));

        assertThat(codes(on)).noneMatch(c -> c.startsWith("doc_sink."));
        assertThat(on.path("pageInfo")).isEqualTo(call(off).path("pageInfo"));
    }

    @Test
    void everyNotAppliedCaseIsControlOffByteForByteOnceItsOneDiagnosticIsRemoved() throws Exception {
        Map<String, String> reasons = new LinkedHashMap<>();
        reasons.put("code-only", "no_doc_row");
        reasons.put("kind-java", "no_doc_row");
        reasons.put("doc-only", "no_code_row");
        reasons.put("already-below", "already_below");
        reasons.put("identifier-phase", "no_doc_row");
        for (Map.Entry<String, String> e : reasons.entrySet()) {
            JsonNode on = on(e.getKey());

            assertThat(hint(on, "doc_sink.not_applied")).as(e.getKey())
                    .containsEntry("reason", e.getValue());
            // Feature 507 (T013): its marker and pointer are stripped, validated, before the comparison.
            assertThat(withoutDocSink(HonestNegativeDelta.strip(on))).as(e.getKey()).isEqualTo(mergeBase(e.getKey()));
        }
    }

    @Test
    void aBlankQueryStaysTheSingleRootCause() throws Exception {
        assertThat(on("blank")).isEqualTo(mergeBase("blank"));
    }

    @Test
    void aFileGroupedPageListsCodeFilesBeforeDocFiles() throws Exception {
        JsonNode off = mergeBase("group-file");
        JsonNode on = on("group-file");

        assertThat(filePaths(off).get(0)).as("precondition").isEqualTo("docs/order-retry.md");
        assertThat(filePaths(on)).containsExactly("src/main/java/com/acme/order/BackoffPolicy.java",
                "src/main/java/com/acme/order/OrderRetryService.java", "docs/order-retry.md",
                "src/main/java/com/acme/order/OrderController.java");
    }

    // ---- helpers ----

    private JsonNode on(String name) throws Exception {
        return call(with(DocSinkFixture.panel().get(name), Map.of("docSink", true)));
    }

    private List<JsonNode> allPages(Map<String, Object> request) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        String cursor = "";
        do {
            JsonNode page = call(cursor.isEmpty() ? request : with(request, Map.of("cursor", cursor)));
            assertThat(codes(page)).doesNotContain("search.cursor_parameter_mismatch");
            out.addAll(rows(page));
            cursor = page.path("pageInfo").path("cursor").asText("");
        } while (!cursor.isEmpty());
        return out;
    }

    private JsonNode call(Map<String, Object> request) throws Exception {
        return JSON.readTree(seam.callText("search_artifacts", request));
    }

    private static Map<String, Object> with(Map<String, Object> request, Map<String, Object> extra) {
        Map<String, Object> copy = new LinkedHashMap<>(request);
        copy.putAll(extra);
        return copy;
    }

    private static JsonNode mergeBase(String name) throws Exception {
        return JSON.readTree(DocSinkMergeBaseBytesTest.mergeBase(name));
    }

    private static List<JsonNode> rows(JsonNode page) {
        List<JsonNode> rows = new ArrayList<>();
        OutputClosureReplyTest.restore(page).path("data").forEach(rows::add);
        return rows;
    }

    private static List<String> ids(JsonNode page) {
        return rows(page).stream().map(r -> r.path("id").asText()).toList();
    }

    private static List<Integer> ranks(JsonNode page) {
        return rows(page).stream().map(r -> r.path("rank").asInt()).toList();
    }

    private static List<String> phases(JsonNode page) {
        return rows(page).stream().map(r -> r.path("matchPhase").asText()).toList();
    }

    private static Map<String, JsonNode> byId(JsonNode page) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        rows(page).forEach(r -> out.put(r.path("id").asText(), r));
        return out;
    }

    /** Control-off's lexical rows re-poured code-first into the lexical positions; GRAPH rows stay. */
    private static List<String> expectedSunk(JsonNode off) {
        return expectedSunk(rows(off));
    }

    private static List<String> expectedSunk(List<JsonNode> rows) {
        List<String> lexical = new ArrayList<>();
        rows.stream().filter(r -> !isGraph(r) && !isDoc(r)).forEach(r -> lexical.add(r.path("id").asText()));
        rows.stream().filter(r -> !isGraph(r) && isDoc(r)).forEach(r -> lexical.add(r.path("id").asText()));
        List<String> out = new ArrayList<>();
        int next = 0;
        for (JsonNode r : rows) {
            out.add(isGraph(r) ? r.path("id").asText() : lexical.get(next++));
        }
        return out;
    }

    private static boolean isGraph(JsonNode row) {
        return "GRAPH".equals(row.path("matchPhase").asText());
    }

    private static boolean isDoc(JsonNode row) {
        return row.path("kind").asText().startsWith("doc.");
    }

    private static List<String> codes(JsonNode page) {
        List<String> codes = new ArrayList<>();
        page.path("diagnostics").forEach(c -> codes.add(c.asText()));
        return codes;
    }

    private static String anchorCode(JsonNode page) {
        return codes(page).stream().filter(c -> c.startsWith("subject_anchor.")).findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hint(JsonNode page, String reason) {
        for (JsonNode h : page.path("refinementHints")) {
            if (reason != null && reason.equals(h.path("reason").asText())) {
                return JSON.convertValue(h.path("suggestedPatch"), Map.class);
            }
        }
        return null;
    }

    private static JsonNode withoutDocSink(JsonNode page) {
        ObjectNode copy = page.deepCopy();
        ArrayNode diagnostics = JSON.createArrayNode();
        page.path("diagnostics").forEach(c -> {
            if (!c.asText().startsWith("doc_sink.")) {
                diagnostics.add(c);
            }
        });
        if (page.has("diagnostics")) {
            copy.set("diagnostics", diagnostics);
        }
        ArrayNode hints = JSON.createArrayNode();
        page.path("refinementHints").forEach(h -> {
            if (!h.path("reason").asText().startsWith("doc_sink.")) {
                hints.add(h);
            }
        });
        if (page.has("refinementHints")) {
            copy.set("refinementHints", hints);
        }
        return copy;
    }

    private static List<String> filePaths(JsonNode page) {
        List<String> paths = new ArrayList<>();
        page.path("files").forEach(f -> paths.add(f.path("path").asText()));
        return paths;
    }
}
