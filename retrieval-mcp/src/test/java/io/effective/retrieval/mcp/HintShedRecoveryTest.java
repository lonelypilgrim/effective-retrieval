package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 394 — the recovery half of the contract (C1–C5, C9, and C6's one non-silent row).
 *
 * <p>Every case here is RED at the pre-feature head, where a page whose advisory `refinementHints`
 * alone exceeds the tool's byte bound is served with ZERO rows: as a 638-byte survivor set
 * (`envelope_too_large`), or — worse — as a 65,410-byte reserved envelope that is almost entirely
 * the hint (`first_item_too_large`). Both numbers are recorded in
 * {@code 394/head-goldens.tsv} under {@code kind=unshed} and are read back here, so a test that says
 * "the shipped code took branch X at this exact fixture" is quoting a capture rather than a memory.
 */
class HintShedRecoveryTest {

    /**
     * The literal, not a reference to the production constant: this is a WIRE value, and a test that
     * read the constant would keep passing if the constant's value were renamed.
     */
    private static final String SHED_CODE = "retrieval.refinement_hints_shed";

    private static final McpResponseSizer SIZER = new McpResponseSizer();
    private final McpResponseTruncator truncator = new McpResponseTruncator(SIZER);
    private static final Map<String, HintShedGoldens.Observation> HEAD = HintShedGoldens.load();

    private static PluginToolDescriptor search() {
        return new SearchArtifactsTool().descriptor();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> served(Object enforced) {
        assertThat(enforced).as("a recovered page is served as the page map, not a wrapper")
                .isInstanceOf(Map.class);
        return (Map<String, Object>) enforced;
    }

    private static int rowsOf(Map<String, Object> served) {
        return served.get("data") instanceof List<?> data ? data.size() : 0;
    }

    private static McpTruncationMetadata truncation(Map<String, Object> served) {
        assertThat(served.get("truncation")).isInstanceOf(McpTruncationMetadata.class);
        return (McpTruncationMetadata) served.get("truncation");
    }

    private static List<Object> diagnostics(Map<String, Object> served) {
        return served.get("diagnostics") instanceof List<?> codes ? new ArrayList<>(codes) : new ArrayList<>();
    }

    /** The same page with the one sheddable key removed — the comparison every recovery claim is against. */
    private static Map<String, Object> withoutHints(Map<String, Object> page) {
        Map<String, Object> copy = new LinkedHashMap<>(page);
        copy.remove("refinementHints");
        return copy;
    }

    private int rowsServedWithoutHints(PluginToolDescriptor descriptor, Map<String, Object> page) {
        Object enforced = truncator.enforce(descriptor, withoutHints(page));
        if (!(enforced instanceof Map<?, ?> map)) {
            return 0;
        }
        return map.get("data") instanceof List<?> data ? data.size() : 0;
    }

    // ------------------------------------------------------------------ US1 / C1, C2, C3

    @Test
    @DisplayName("SC-001: five rows survive a 70,000-byte advisory hint, in 1,957 bytes where the head served 638 and nothing")
    void theRowsSurviveTheHint() {
        Map<String, Object> page = RowCarryingPages.search(5, 40, "h".repeat(70_000));
        HintShedGoldens.Observation head = HEAD.get("unshed-5x40-hint-70000");
        assertThat(head.rows()).as("the captured head served no rows").isZero();
        assertThat(head.reason()).isEqualTo("envelope_too_large");
        assertThat(head.bytes()).isEqualTo(638);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(rowsOf(served)).isEqualTo(5);
        assertThat(served).doesNotContainKey("refinementHints");
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
        assertThat(truncation(served).droppedResults()).isZero();
        assertThat(SIZER.estimateUtf8Bytes(served)).isEqualTo(1_957);
    }

    @Test
    @DisplayName("C2: the recovered row count EQUALS the hint-free row count — 72 on the 100x800 shape, not merely non-zero")
    void theRecoveredRowCountEqualsTheHintFreeRowCount() {
        for (int hintBody : List.of(64_500, 65_000, 200_000)) {
            Map<String, Object> page = RowCarryingPages.search(100, 800, "h".repeat(hintBody));
            int hintFree = rowsServedWithoutHints(search(), page);

            Map<String, Object> served = served(truncator.enforce(search(), page));

            assertThat(rowsOf(served)).as("hint body " + hintBody).isEqualTo(hintFree).isEqualTo(72);
            assertThat(truncation(served).droppedResults()).as("hint body " + hintBody).isEqualTo(28);
        }
    }

    @Test
    @DisplayName("C1: on every shape whose rows fit without the hints, rows are served with them")
    void everyShapeThatRecoversRowsWithoutHintsServesRowsWithThem() {
        List<Map<String, Object>> pages = List.of(
                RowCarryingPages.search(5, 40, "h".repeat(64_420)),
                RowCarryingPages.search(5, 40, "h".repeat(70_000)),
                RowCarryingPages.search(5, 40, "h".repeat(200_000)),
                RowCarryingPages.search(20, 1_500, "h".repeat(70_000)),
                RowCarryingPages.search(100, 800, "h".repeat(64_500)));

        for (Map<String, Object> page : pages) {
            int hintFree = rowsServedWithoutHints(search(), page);
            assertThat(hintFree).as("the fixture is only interesting if the hint-free page serves rows")
                    .isGreaterThanOrEqualTo(1);

            assertThat(rowsOf(served(truncator.enforce(search(), page))))
                    .as("hint size " + hintSize(page)).isEqualTo(hintFree);
        }
    }

    private static int hintSize(Map<String, Object> page) {
        return SIZER.estimateUtf8Bytes(page.get("refinementHints"));
    }

    // ------------------------------------------------------------------ US1 / C5 — BOTH zero-row states

    @Test
    @DisplayName("C5/TQ-003: the first_item_too_large boundary recovers — the head spent 65,410 of 65,536 bytes on the hint and served nothing")
    void theFirstItemTooLargeBoundaryRecovers() {
        Map<String, Object> page = RowCarryingPages.search(5, 40, "h".repeat(64_420));
        HintShedGoldens.Observation head = HEAD.get("unshed-5x40-hint-64420");
        assertThat(head.reason()).as("this fixture is on the first_item_too_large branch, not envelope_too_large")
                .isEqualTo("first_item_too_large");
        assertThat(head.rows()).isZero();
        assertThat(head.bytes()).as("the head paid almost the whole budget for zero rows").isEqualTo(65_410);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(rowsOf(served)).isEqualTo(5);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
        assertThat(diagnostics(served)).contains(SHED_CODE);
    }

    @Test
    @DisplayName("C5/TQ-007: the retry also fires from the survivor state, whose object has NO data key at all")
    void bothZeroRowStatesRecover() {
        Map<String, Object> envelopeCase = RowCarryingPages.search(5, 40, "h".repeat(70_000));
        Map<String, Object> firstItemCase = RowCarryingPages.search(5, 40, "h".repeat(64_420));
        assertThat(HEAD.get("unshed-5x40-hint-70000").reason()).isEqualTo("envelope_too_large");
        assertThat(HEAD.get("unshed-5x40-hint-64420").reason()).isEqualTo("first_item_too_large");

        assertThat(rowsOf(served(truncator.enforce(search(), envelopeCase)))).isEqualTo(5);
        assertThat(rowsOf(served(truncator.enforce(search(), firstItemCase)))).isEqualTo(5);
    }

    // ------------------------------------------------------------------ US1 / C4 — the bound, tightly

    @Test
    @DisplayName("C4/FR-007: the recovered page fits the bound WITH the shed disclosure inside it, on the tight-fit shape")
    void theRecoveredPageFitsTheBoundWithTheDisclosureInsideIt() {
        Map<String, Object> page = RowCarryingPages.search(100, 800, "h".repeat(64_500));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(diagnostics(served)).contains(SHED_CODE);
        int bytes = SIZER.estimateUtf8Bytes(served);
        assertThat(bytes).isEqualTo(65_094).isLessThanOrEqualTo(search().maxResponseSize());
        assertThat(truncation(served).returnedSize())
                .as("the record describes the object it sits in")
                .isEqualTo(bytes);
        assertThat(search().maxResponseSize() - bytes)
                .as("the margin is small enough that a disclosure added AFTER sizing could break the bound")
                .isLessThan(1_000);
    }

    // ------------------------------------------------------------------ US1 / C9 — shape, not tool name

    @Test
    @DisplayName("C9: the structural_search envelope recovers too — the trigger is the key, not the tool")
    void theStructuralShapeRecoversToo() {
        Map<String, Object> page = RowCarryingPages.structural(5, 40);
        page.put("refinementHints", RowCarryingPages.search(1, 1, "h".repeat(70_000)).get("refinementHints"));
        assertThat(page).as("built from the structural envelope, not a relabelled search page")
                .doesNotContainKey("continuation").doesNotContainKey("tokenizationMode");

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(rowsOf(served)).isEqualTo(5);
        assertThat(served).doesNotContainKey("refinementHints");
        assertThat(diagnostics(served)).contains(SHED_CODE);
    }

    // ------------------------------------------------------------------ US1 / SC-003 — the sweep

    @Test
    @DisplayName("SC-003: over hint bodies [63000, 66000] the 5x40 page never serves zero rows; the minimum is 1, at 64,228")
    void noHintBodyServesZeroRows() {
        int minimum = Integer.MAX_VALUE;
        int minimumAt = -1;
        for (int hintBody = 63_000; hintBody <= 66_000; hintBody++) {
            Map<String, Object> page = RowCarryingPages.search(5, 40, "h".repeat(hintBody));
            Object enforced = truncator.enforce(search(), page);
            int rows = enforced == page ? 5 : rowsOf(served(enforced));
            if (rows < minimum) {
                minimum = rows;
                minimumAt = hintBody;
            }
        }
        assertThat(minimum).as("no hint body serves zero rows").isEqualTo(1);
        assertThat(minimumAt).as("the disclosed limit: the shed does not fire when a row is already served")
                .isEqualTo(64_228);
    }

    // ------------------------------------------------------------------ US2 / C3 — the disclosure

    @Test
    @DisplayName("FR-004/FR-004a: a recovered page is a fully formed bounded page and its diagnostics keep the producer's codes first")
    void theRecoveredPageIsAFullyFormedBoundedPage() {
        Map<String, Object> page = RowCarryingPages.search(5, 40, "h".repeat(70_000));
        List<Object> producerCodes = new ArrayList<>((List<?>) page.get("diagnostics"));
        assertThat(producerCodes).as("the fixture emits its own codes").isNotEmpty();

        Map<String, Object> served = served(truncator.enforce(search(), page));

        List<Object> expected = new ArrayList<>(producerCodes);
        expected.add(SHED_CODE);
        expected.add("retrieval.response_truncated");
        assertThat(diagnostics(served)).containsExactlyElementsOf(expected);
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
        assertThat(truncation(served).measuredOriginalSize())
                .as("the record reports the page as the PRODUCER built it, hints included")
                .isGreaterThan(70_000);
        assertThat(new ArrayList<>(served.keySet()))
                .as("no producer key but refinementHints is removed or reordered")
                .containsExactly("generationId", "data", "summary", "truncated", "diagnostics",
                        "responseConfidence", "continuation", "pageInfo", "tokenizationMode",
                        "truncation", "followUpHints");
    }

    @Test
    @DisplayName("FR-004: a page whose diagnostics cannot carry the disclosure is NOT shed — never remove a key silently")
    void aPageThatCannotDiscloseTheShedIsNotShed() {
        // Found by the fresh-Opus final review. `shedHints` appends the code to `diagnostics`; a
        // non-collection value is copied through and `putIfAbsent` no-ops on the key already there, so
        // the hints would have been removed with NO record — the exact state US2 exists to prevent, and
        // the mirror of the `refinementHints`-not-a-collection case the feature already guarded.
        for (Object malformed : List.of("retrieval.ok", Map.of("code", "retrieval.ok"), 42)) {
            Map<String, Object> page = new LinkedHashMap<>(RowCarryingPages.search(5, 40, "h".repeat(70_000)));
            page.put("diagnostics", malformed);

            Map<String, Object> served = served(truncator.enforce(search(), page));

            assertThat(served).as("diagnostics=%s: the hints are not removed", malformed)
                    .doesNotContainKey("data");
            assertThat(truncation(served).reason()).as("diagnostics=%s", malformed)
                    .isEqualTo("envelope_too_large");
            assertThat(String.valueOf(served)).as("diagnostics=%s: nothing is shed, so nothing is undisclosed", malformed)
                    .doesNotContain(SHED_CODE);
        }
    }

    @Test
    @DisplayName("FR-004: a NULL diagnostics is still shed — putIfAbsent creates the list, so the disclosure lands")
    void aNullDiagnosticsIsStillShedBecauseTheDisclosureCanBeCreated() {
        Map<String, Object> page = new LinkedHashMap<>(RowCarryingPages.search(5, 40, "h".repeat(70_000)));
        page.put("diagnostics", null);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(rowsOf(served)).isEqualTo(5);
        assertThat(diagnostics(served)).containsExactly(SHED_CODE, "retrieval.response_truncated");
    }

    @Test
    @DisplayName("FR-004a: a fully recovered page does NOT tell the caller to page through rows that do not exist")
    void aFullyRecoveredPageDoesNotProposeAPointlessRetry() {
        // Before this feature, `response_too_large` with droppedResults == 0 was arithmetically
        // unreachable on a row-carrying page, so the stock ADJUST_BOUNDS sentence never had to be true
        // here — and it is not. Found by the fresh-Opus final review.
        Map<String, Object> whole = served(truncator.enforce(search(), RowCarryingPages.search(5, 40, "h".repeat(70_000))));
        assertThat(truncation(whole).droppedResults()).isZero();
        McpFollowUpHint hint = (McpFollowUpHint) ((List<?>) whole.get("followUpHints")).get(0);
        assertThat(hint.reason()).doesNotContain("page through the rest")
                .contains("none were withheld");

        // and the partially recovered page keeps the stock sentence, which IS true there
        Map<String, Object> partial = served(truncator.enforce(search(), RowCarryingPages.search(100, 800, "h".repeat(64_500))));
        assertThat(truncation(partial).droppedResults()).isEqualTo(28);
        McpFollowUpHint partialHint = (McpFollowUpHint) ((List<?>) partial.get("followUpHints")).get(0);
        assertThat(partialHint.reason()).contains("page through the rest");
    }

    @Test
    @DisplayName("US5.4: a producer that wrote no diagnostics still gets both codes, and nothing throws")
    void aPageWithNoDiagnosticsKeyStillDisclosesTheShed() {
        Map<String, Object> page = new LinkedHashMap<>(RowCarryingPages.search(5, 40, "h".repeat(70_000)));
        page.remove("diagnostics");

        assertThatCode(() -> truncator.enforce(search(), page)).doesNotThrowAnyException();
        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(rowsOf(served)).isEqualTo(5);
        assertThat(diagnostics(served)).containsExactly(
                SHED_CODE, "retrieval.response_truncated");
    }
}
