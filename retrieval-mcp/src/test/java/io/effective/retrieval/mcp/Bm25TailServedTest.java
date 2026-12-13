package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 508 (US1-US3, FR-002..FR-006, T011/T013): {@code bm25Tail} through the real {@code search_artifacts}
 * registration over the synthetic {@link Bm25TailFixture} corpus. Control-off is always the merge base's own
 * bytes ({@link Bm25TailMergeBaseBytesTest}), so every precondition below is what the merge base served.
 */
class Bm25TailServedTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String POLICY = "java.class:com.acme.refund.RefundPolicy";
    private static final String CANCEL = "java.method:com.acme.order.SubmitOrderAction#cancel()";
    private static final String LEDGER = "java.class:com.acme.refund.RefundLedger";

    @TempDir
    Path projectRoot;

    private MaddSeamTestSupport seam;

    @BeforeEach
    void serve() {
        seam = Bm25TailFixture.seam(projectRoot);
    }

    @Test
    void anAppliedPageServesControlOffsRowsUnchangedThenTheFullTextRows() throws Exception {
        JsonNode off = mergeBase("short-circuit");
        assertThat(phases(off)).as("precondition: control-off short-circuits").containsOnly("PROBE");
        assertThat(ids(off)).as("precondition: the text-only matches are missing").doesNotContain(POLICY, CANCEL);

        JsonNode on = on("short-circuit");

        List<JsonNode> rows = rows(on);
        assertThat(rows.subList(0, rows(off).size())).as("control-off's rows lead, byte for byte")
                .containsExactlyElementsOf(rows(off));
        List<JsonNode> tail = rows.subList(rows(off).size(), rows.size());
        assertThat(tail).isNotEmpty().allSatisfy(r -> assertThat(r.path("matchPhase").asText()).isEqualTo("BM25"));
        assertThat(tail.stream().map(r -> r.path("id").asText()).toList()).contains(POLICY, CANCEL, LEDGER);
        assertThat(ranks(on)).containsExactlyElementsOf(sequence(rows.size()));
        assertThat(codes(on)).containsOnlyOnce("bm25_tail.applied").doesNotContain("bm25_tail.not_applied");
        Map<String, Object> hint = hint(on, "bm25_tail.applied");
        assertThat(hint).containsOnlyKeys("queryTerms", "appendedCount");
        assertThat(hint.keySet()).containsExactly("queryTerms", "appendedCount");
        assertThat(hint.get("appendedCount")).isEqualTo(tail.size());
    }

    @Test
    void everyNotAppliedCaseIsControlOffByteForByteOnceItsOneDiagnosticIsRemoved() throws Exception {
        Map<String, String> reasons = new LinkedHashMap<>();
        reasons.put("single-token", "single_token");
        reasons.put("probe-ineligible", "probe_not_eligible");
        reasons.put("no-new-row", "no_new_row");
        for (Map.Entry<String, String> e : reasons.entrySet()) {
            JsonNode on = on(e.getKey());

            assertThat(codes(on)).as(e.getKey()).containsOnlyOnce("bm25_tail.not_applied")
                    .doesNotContain("bm25_tail.applied");
            assertThat(hint(on, "bm25_tail.not_applied")).as(e.getKey()).containsEntry("reason", e.getValue());
            assertThat(withoutTail(on)).as(e.getKey()).isEqualTo(mergeBase(e.getKey()));
        }
        assertThat(phases(mergeBase("no-new-row"))).as("precondition: no-new-row short-circuits")
                .containsOnly("PROBE");
        assertThat(phases(mergeBase("probe-ineligible"))).as("precondition: BM25 already ran").contains("BM25");
    }

    @Test
    void aBlankQueryReachesNoLaneAndStaysControlOff() throws Exception {
        JsonNode on = on("blank");

        assertThat(codes(on)).noneMatch(c -> c.startsWith("bm25_tail."));
        assertThat(on).isEqualTo(mergeBase("blank"));
    }

    @Test
    void aRemovalFilterDoesNotChangeTheOutcome() throws Exception {
        JsonNode off = mergeBase("phase-bm25");
        JsonNode on = on("phase-bm25");

        assertThat(codes(on)).as("FR-004: decided before the filter").containsOnlyOnce("bm25_tail.applied");
        assertThat(rows(on)).as("phaseFilter BM25 removes exactly the tail").containsExactlyElementsOf(rows(off));
    }

    @Test
    void anAppliedCursorPagesTheLongerListAndMismatchesTheOtherModeBothWays() throws Exception {
        Map<String, Object> request = Bm25TailFixture.panel().get("small-page");
        JsonNode offPage1 = mergeBase("small-page");
        JsonNode onPage1 = on("small-page");
        String onCursor = onPage1.path("pageInfo").path("cursor").asText();
        String offCursor = offPage1.path("pageInfo").path("cursor").asText();
        assertThat(rows(onPage1)).as("page 1 is control-off's page 1").containsExactlyElementsOf(rows(offPage1));
        assertThat(codes(onPage1)).containsOnlyOnce("bm25_tail.applied");
        assertThat(onCursor).isNotBlank().isNotEqualTo(offCursor);

        List<JsonNode> served = allPages(with(request, Map.of("bm25Tail", true)));
        JsonNode whole = call(with(request, Map.of("bm25Tail", true, "maxResults", 20)));
        assertThat(served.stream().map(r -> r.path("id").asText()).toList())
                .containsExactlyElementsOf(ids(whole));

        JsonNode crossOff = call(with(request, Map.of("cursor", onCursor)));
        JsonNode crossOn = call(with(request, Map.of("bm25Tail", true, "cursor", offCursor)));
        assertThat(codes(crossOff)).contains("search.cursor_parameter_mismatch");
        assertThat(codes(crossOn)).contains("search.cursor_parameter_mismatch");
    }

    @Test
    void aNotAppliedCursorIsControlOffsCursorAndReplaysAcrossModes() throws Exception {
        Map<String, Object> offRequest = with(Bm25TailFixture.panel().get("single-token"), Map.of("maxResults", 1));
        Map<String, Object> onRequest = with(offRequest, Map.of("bm25Tail", true));
        String offCursor = call(offRequest).path("pageInfo").path("cursor").asText("");
        String onCursor = call(onRequest).path("pageInfo").path("cursor").asText("");

        assertThat(offCursor).as("precondition: a second page").isNotBlank();
        assertThat(onCursor).isEqualTo(offCursor);
        JsonNode onWithOffCursor = call(with(onRequest, Map.of("cursor", offCursor)));
        assertThat(codes(onWithOffCursor)).doesNotContain("search.cursor_parameter_mismatch");
        assertThat(ids(onWithOffCursor)).isEqualTo(ids(call(with(offRequest, Map.of("cursor", onCursor)))))
                .isNotEmpty();
    }

    @Test
    void theDocSinkRepoursTheLongerLexicalBlockCodeFirst() throws Exception {
        JsonNode off = mergeBase("doc-sink");
        JsonNode on = on("doc-sink");

        assertThat(codes(off)).as("precondition: docSink alone applied").contains("doc_sink.applied");
        assertThat(codes(on)).contains("doc_sink.applied", "bm25_tail.applied");
        List<JsonNode> lexical = rows(on).stream().filter(r -> !"GRAPH".equals(r.path("matchPhase").asText())).toList();
        int firstDoc = indexOfFirst(lexical, true);
        assertThat(firstDoc).as("a doc row is served").isNotNegative();
        assertThat(lexical.subList(firstDoc, lexical.size()))
                .as("every documentation row follows every code row, tail code rows included")
                .allSatisfy(r -> assertThat(isDoc(r)).isTrue());
        assertThat(ids(on)).contains(POLICY, CANCEL);
    }

    @Test
    void aCollapsedPageNestsTheTailMemberUnderTheProbeTypeAndCountsIt() throws Exception {
        JsonNode on = on("collapse-members");

        JsonNode action = rows(on).stream()
                .filter(r -> r.path("id").asText().equals("java.class:com.acme.order.SubmitOrderAction"))
                .findFirst().orElseThrow();
        List<String> members = new ArrayList<>();
        action.path("members").forEach(m -> members.add(m.path("id").asText()));
        assertThat(members).contains(CANCEL);
        // Served members carry no matchPhase, so the count is read as what the tail ADDED: every id on the page,
        // top-level and nested, that control-off's collapsed page did not serve (plan D1: counted before collapse).
        Set<String> offIds = allIds(mergeBase("collapse-members"));
        assertThat(offIds).as("precondition: control-off nests nothing").doesNotContain(CANCEL);
        Set<String> added = new LinkedHashSet<>(allIds(on));
        added.removeAll(offIds);
        // Opus diff r1 Optional: a reseeded GRAPH row is not a tail row.
        rows(on).stream().filter(r -> "GRAPH".equals(r.path("matchPhase").asText()))
                .forEach(r -> added.remove(r.path("id").asText()));
        assertThat(hint(on, "bm25_tail.applied").get("appendedCount")).isEqualTo(added.size());
        assertThat(added).contains(POLICY, CANCEL);
    }

    private static Set<String> allIds(JsonNode page) {
        Set<String> out = new LinkedHashSet<>();
        for (JsonNode r : rows(page)) {
            out.add(r.path("id").asText());
            r.path("members").forEach(m -> out.add(m.path("id").asText()));
        }
        return out;
    }

    @Test
    void aFileGroupedPageListsControlOffsFilesFirstThenTheTailsFiles() throws Exception {
        List<String> off = filePaths(mergeBase("group-file"));
        List<String> on = filePaths(on("group-file"));

        assertThat(off).as("precondition").doesNotContain("src/main/java/com/acme/refund/RefundPolicy.java");
        assertThat(on.subList(0, off.size())).containsExactlyElementsOf(off);
        assertThat(on.subList(off.size(), on.size())).contains("src/main/java/com/acme/refund/RefundPolicy.java");
    }

    @Test
    void theSubjectAnchorSeesANamedSubjectThatOnlyTheTailReached(@TempDir Path anchorRoot) throws Exception {
        // Spec SC-003's "anchor posture divergence": control-off has no row for the resolved subject, so the
        // anchor declines with no_anchor_row; the tail serves that row directly below the leading probe row,
        // so the same anchor now finds it and declines with already_leading. The leading row is unchanged.
        MaddSeamTestSupport anchor = Bm25TailFixture.anchorSeam(anchorRoot);
        Map<String, Object> request = Bm25TailFixture.request("submit RefundPolicy", Map.of());
        JsonNode off = JSON.readTree(anchor.callText("search_artifacts", request));
        assertThat(phases(off)).as("precondition: control-off short-circuits").containsOnly("PROBE");
        assertThat(ids(off)).as("precondition: the named subject's row is missing").doesNotContain(POLICY);
        assertThat(hint(off, "subject_seed.applied").get("subjectIds").toString()).contains(POLICY);
        assertThat(hint(off, "subject_anchor.not_applied").get("reason")).isEqualTo("no_anchor_row");

        JsonNode on = JSON.readTree(anchor.callText("search_artifacts", with(request, Map.of("bm25Tail", true))));

        assertThat(codes(on)).contains("bm25_tail.applied");
        assertThat(ids(on).get(0)).isEqualTo(ids(off).get(0));
        assertThat(ids(on).get(1)).as("the tail reached the subject directly below the leading row").isEqualTo(POLICY);
        assertThat(hint(on, "subject_anchor.not_applied").get("reason")).isEqualTo("already_leading");
    }

    @Test
    void roleDemotionStillMovesAMessageBundleProbeRowToTheEndBelowTheTail(@TempDir Path bundleRoot) throws Exception {
        // Opus diff r1 Important 1: the phase order holds in the lane's ranked list; feature 296's role demotion
        // runs after it on the longer list and moves the message-bundle row to the end, now below the tail.
        MaddSeamTestSupport bundle = Bm25TailFixture.bundleSeam(bundleRoot);
        Map<String, Object> request = Bm25TailFixture.request("submit refund", Map.of());
        JsonNode off = JSON.readTree(bundle.callText("search_artifacts", request));
        List<JsonNode> offLexical = lexical(off);
        assertThat(phases(off)).as("precondition: control-off short-circuits").doesNotContain("BM25");
        assertThat(offLexical.getLast().path("id").asText()).as("precondition: demoted to the end")
                .isEqualTo(Bm25TailFixture.BUNDLE);
        assertThat(offLexical.getLast().path("matchPhase").asText()).as("precondition: a probe-lane row")
                .isNotEqualTo("BM25");

        JsonNode on = JSON.readTree(bundle.callText("search_artifacts", with(request, Map.of("bm25Tail", true))));

        assertThat(codes(on)).contains("bm25_tail.applied");
        List<JsonNode> onLexical = lexical(on);
        assertThat(onLexical.getLast().path("id").asText()).isEqualTo(Bm25TailFixture.BUNDLE);
        List<JsonNode> beforeBundle = onLexical.subList(0, onLexical.size() - 1);
        assertThat(beforeBundle.stream().filter(r -> "BM25".equals(r.path("matchPhase").asText())))
                .as("tail rows sit between the other probe rows and the demoted bundle row").isNotEmpty();
        List<String> offLead = offLexical.subList(0, offLexical.size() - 1).stream()
                .map(r -> r.path("id").asText()).toList();
        assertThat(beforeBundle.subList(0, offLead.size()).stream().map(r -> r.path("id").asText()).toList())
                .as("every other control-off lexical row still leads, in order").isEqualTo(offLead);
    }

    @Test
    void anUnavailableIndexReportsNoTailOutcome(@TempDir Path emptyRoot) throws Exception {
        MaddSeamTestSupport none = Bm25TailFixture.unindexedSeam(emptyRoot);
        JsonNode on = JSON.readTree(none.callText("search_artifacts",
                with(Bm25TailFixture.request("submit refund", Map.of()), Map.of("bm25Tail", true))));

        assertThat(rows(on)).isEmpty();
        assertThat(codes(on)).as("precondition: the request was served").isNotEmpty()
                .noneMatch(c -> c.startsWith("bm25_tail."));
        assertThat(on.path("refinementHints").toString()).doesNotContain("bm25_tail.");
    }

    @Test
    void withTheAppendixOffNoGraphRowIsServed() throws Exception {
        JsonNode on = on("no-graph");

        assertThat(codes(on)).containsOnlyOnce("bm25_tail.applied");
        assertThat(phases(on)).doesNotContain("GRAPH");
        assertThat(rows(on).subList(0, rows(mergeBase("no-graph")).size()))
                .containsExactlyElementsOf(rows(mergeBase("no-graph")));
    }

    @Test
    void aKindFilteredRequestWhoseTailWasNotAppliedIsControlOffOnceItsOneDiagnosticIsRemoved(@TempDir Path seedRoot)
            throws Exception {
        // Feature 513 (FR-001/FR-002, SC-001): the java.method filter makes the filtered probe ineligible, while the
        // kind-stripped seed search short-circuits. With the request's control carried into that seed search, the
        // tail applied there, RefundPolicy seeded the appendix and its caller AuditJob#scan was served as a GRAPH
        // row that control-off never serves, under a not_applied diagnostic.
        MaddSeamTestSupport seeds = Bm25TailFixture.seedSeam(seedRoot);
        Map<String, Object> request = Bm25TailFixture.request("submit refund", Map.of("kindFilter", "java.method"));
        Map<String, Object> unfiltered = Bm25TailFixture.request("submit refund", Map.of());
        JsonNode unfilteredOn = call(seeds, with(unfiltered, Map.of("bm25Tail", true)));
        assertThat(phases(call(seeds, unfiltered))).as("precondition: the unfiltered search short-circuits")
                .doesNotContain("BM25");
        assertThat(codes(unfilteredOn)).as("precondition: unfiltered, the tail applies")
                .contains("bm25_tail.applied");
        assertThat(ids(unfilteredOn)).as("precondition: a tail row reaches the caller through the appendix")
                .contains(POLICY, Bm25TailFixture.AUDIT_JOB);
        JsonNode off = call(seeds, request);
        assertThat(phases(off)).as("precondition: the filtered probe is ineligible, so BM25 already ran")
                .contains("BM25");
        assertThat(ids(off)).as("precondition: control-off does not reach the caller")
                .doesNotContain(Bm25TailFixture.AUDIT_JOB);

        JsonNode on = call(seeds, with(request, Map.of("bm25Tail", true)));

        assertThat(codes(on)).containsOnlyOnce("bm25_tail.not_applied").doesNotContain("bm25_tail.applied");
        assertThat(hint(on, "bm25_tail.not_applied")).containsEntry("reason", "probe_not_eligible");
        assertThat(ids(on)).doesNotContain(Bm25TailFixture.AUDIT_JOB);
        assertThat(withoutTail(on)).isEqualTo(off);
    }

    @Test
    void aKindFilteredNotAppliedCursorPagesControlOffsList(@TempDir Path seedRoot) throws Exception {
        // Feature 513 (FR-002, 508 FR-005): the not-applied cursor is control-off's, so the list it pages must be too.
        MaddSeamTestSupport seeds = Bm25TailFixture.seedSeam(seedRoot);
        Map<String, Object> off = Bm25TailFixture.request("submit refund",
                Map.of("kindFilter", "java.method", "maxResults", 1));
        Map<String, Object> on = with(off, Map.of("bm25Tail", true));

        List<JsonNode> offPages = allPages(seeds, off);
        List<JsonNode> onPages = allPages(seeds, on);

        assertThat(offPages).as("precondition: more than one page").hasSizeGreaterThan(1);
        assertThat(onPages).hasSameSizeAs(offPages);
        for (int i = 0; i < offPages.size(); i++) {
            assertThat(withoutTail(onPages.get(i))).as("page %d", i + 1).isEqualTo(offPages.get(i));
        }
    }

    @Test
    void aKindFilteredRequestWhoseTailAppliedStillSeedsTheAppendixFromTheTail(@TempDir Path seedRoot)
            throws Exception {
        // Feature 513 (FR-001/FR-003, US2): with the tail applied, the seed search keeps it, as master and 508 do.
        // AuditReport calls RefundPolicy, which only the tail reaches, so it is served only from a tail seed.
        MaddSeamTestSupport seeds = Bm25TailFixture.seedSeam(seedRoot);
        Map<String, Object> request = Bm25TailFixture.request("submit refund", Map.of("kindFilter", "java.class"));
        JsonNode off = call(seeds, request);
        assertThat(phases(off)).as("precondition: the filtered search short-circuits").doesNotContain("BM25");
        assertThat(ids(off)).as("precondition: control-off does not reach the report")
                .doesNotContain(POLICY, Bm25TailFixture.AUDIT_REPORT);

        JsonNode on = call(seeds, with(request, Map.of("bm25Tail", true)));

        assertThat(codes(on)).containsOnlyOnce("bm25_tail.applied");
        assertThat(ids(on)).contains(POLICY, Bm25TailFixture.AUDIT_REPORT);
        assertThat(rows(on).stream().filter(r -> Bm25TailFixture.AUDIT_REPORT.equals(r.path("id").asText()))
                .map(r -> r.path("matchPhase").asText()).toList()).containsExactly("GRAPH");
    }

    @Test
    void aKindFilteredNoNewRowRequestIsControlOffOnceItsOneDiagnosticIsRemoved(@TempDir Path seedRoot)
            throws Exception {
        // Feature 513 (FR-001/FR-002; final diff gate r1, Opus Important 1): the second not-applied shape. The
        // java.class filter keeps the probe eligible, and the filtered tail adds no new row (no_new_row). The
        // kind-stripped seed search's tail would add CourierDesk#dispatch, whose caller DispatchBoard is a class.
        MaddSeamTestSupport seeds = Bm25TailFixture.courierSeam(seedRoot);
        Map<String, Object> request = Bm25TailFixture.request("ship courier", Map.of("kindFilter", "java.class"));
        JsonNode unfilteredOn = call(seeds, Bm25TailFixture.request("ship courier", Map.of("bm25Tail", true)));
        assertThat(codes(unfilteredOn)).as("precondition: unfiltered, the tail applies")
                .contains("bm25_tail.applied");
        assertThat(ids(unfilteredOn)).as("precondition: a tail row reaches the caller through the appendix")
                .contains(Bm25TailFixture.COURIER_DESK, Bm25TailFixture.DISPATCH_BOARD);
        JsonNode off = call(seeds, request);
        assertThat(phases(off)).as("precondition: the filtered search short-circuits").doesNotContain("BM25");
        assertThat(ids(off)).as("precondition: control-off does not reach the caller")
                .doesNotContain(Bm25TailFixture.DISPATCH_BOARD);

        JsonNode on = call(seeds, with(request, Map.of("bm25Tail", true)));

        assertThat(codes(on)).containsOnlyOnce("bm25_tail.not_applied").doesNotContain("bm25_tail.applied");
        assertThat(hint(on, "bm25_tail.not_applied")).containsEntry("reason", "no_new_row");
        assertThat(ids(on)).doesNotContain(Bm25TailFixture.DISPATCH_BOARD);
        assertThat(withoutTail(on)).isEqualTo(off);
    }

    // ---- helpers ----

    private static JsonNode call(MaddSeamTestSupport target, Map<String, Object> request) throws Exception {
        return JSON.readTree(target.callText("search_artifacts", request));
    }

    private static List<JsonNode> allPages(MaddSeamTestSupport target, Map<String, Object> request)
            throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        String cursor = "";
        do {
            JsonNode page = call(target, cursor.isEmpty() ? request : with(request, Map.of("cursor", cursor)));
            assertThat(codes(page)).doesNotContain("search.cursor_parameter_mismatch");
            pages.add(page);
            cursor = page.path("pageInfo").path("cursor").asText("");
        } while (!cursor.isEmpty());
        return pages;
    }

    private JsonNode on(String name) throws Exception {
        return call(with(Bm25TailFixture.panel().get(name), Map.of("bm25Tail", true)));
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

    private static List<JsonNode> lexical(JsonNode page) {
        return rows(page).stream().filter(r -> !"GRAPH".equals(r.path("matchPhase").asText())).toList();
    }

    private static JsonNode mergeBase(String name) throws Exception {
        return JSON.readTree(Bm25TailMergeBaseBytesTest.mergeBase(name));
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

    private static List<Integer> sequence(int n) {
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(i);
        }
        return out;
    }

    private static List<String> phases(JsonNode page) {
        return rows(page).stream().map(r -> r.path("matchPhase").asText()).toList();
    }

    private static boolean isDoc(JsonNode row) {
        return row.path("kind").asText().startsWith("doc.");
    }

    private static int indexOfFirst(List<JsonNode> rows, boolean doc) {
        for (int i = 0; i < rows.size(); i++) {
            if (isDoc(rows.get(i)) == doc) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> codes(JsonNode page) {
        List<String> codes = new ArrayList<>();
        page.path("diagnostics").forEach(c -> codes.add(c.asText()));
        return codes;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hint(JsonNode page, String reason) {
        for (JsonNode h : page.path("refinementHints")) {
            if (reason.equals(h.path("reason").asText())) {
                return JSON.convertValue(h.path("suggestedPatch"), Map.class);
            }
        }
        return null;
    }

    private static JsonNode withoutTail(JsonNode page) {
        // Feature 513 (final diff gate r1, Opus Optional 1): the strip must not hide a duplicated tail entry. At
        // most one, not exactly one: a blank query never reaches the lane, so it records no outcome.
        assertThat(codes(page).stream().filter(c -> c.startsWith("bm25_tail.")).count())
                .as("tail diagnostics").isLessThanOrEqualTo(1);
        List<String> tailHints = new ArrayList<>();
        page.path("refinementHints").forEach(h -> tailHints.add(h.path("reason").asText()));
        assertThat(tailHints.stream().filter(r -> r.startsWith("bm25_tail.")).count())
                .as("tail hints").isLessThanOrEqualTo(1);
        ObjectNode copy = page.deepCopy();
        ArrayNode diagnostics = JSON.createArrayNode();
        page.path("diagnostics").forEach(c -> {
            if (!c.asText().startsWith("bm25_tail.")) {
                diagnostics.add(c);
            }
        });
        if (page.has("diagnostics")) {
            copy.set("diagnostics", diagnostics);
        }
        ArrayNode hints = JSON.createArrayNode();
        page.path("refinementHints").forEach(h -> {
            if (!h.path("reason").asText().startsWith("bm25_tail.")) {
                hints.add(h);
            }
        });
        if (page.has("refinementHints")) {
            if (hints.isEmpty()) {
                copy.remove("refinementHints"); // the tail's hint was the only one; control-off omits the key
            } else {
                copy.set("refinementHints", hints);
            }
        }
        return copy;
    }

    private static List<String> filePaths(JsonNode page) {
        List<String> paths = new ArrayList<>();
        page.path("files").forEach(f -> paths.add(f.path("path").asText()));
        return paths;
    }
}
