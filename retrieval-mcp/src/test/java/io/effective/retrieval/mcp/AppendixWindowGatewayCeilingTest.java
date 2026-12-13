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
 * Feature 364, US2-AS5 / FR-006a — the SECOND response-size ceiling.
 *
 * <p>Two ceilings bind a search response. The in-path byte budget
 * ({@code RetrievalControls.maxResponseSize}, record default 32,768) is enforced inside the read
 * model by trimming from the tail of the page, which is where the additive extension lives — that
 * leg is covered by {@code AppendixWindowServiceTest}. The gateway ceiling is separate: the
 * {@code search_artifacts} descriptor declares <b>65,536</b> bytes and {@link McpResponseTruncator}
 * enforces it above the service.
 *
 * <p><b>Why this matters more for `additive` than for anything before it.</b> An additive page can
 * exceed {@code maxResults} by up to the appendix bound, so it is the first posture that can grow a
 * response without the caller asking for more rows. If the gateway answered such a page with zero
 * rows, the feature would convert a working query into an empty one — and a zero-row gateway answer
 * is a failure this project has recorded before.
 *
 * <p>It does not. The truncator <b>truncates</b>, keeping the longest prefix that fits, and returns
 * an empty preview only in the {@code first_item_too_large} case — a property of one oversized ROW,
 * not of page length, and therefore unreachable by adding rows. That is the claim these cases pin,
 * because it is the reason FR-006a needs no new gateway code.
 *
 * <p><b>Feature 387 correction.</b> The four original cases drive a {@link java.util.List}, which is
 * the truncator's COLLECTION branch. The shipped {@code search_artifacts} payload is a {@link Map}
 * of envelope keys with the rows under {@code data}, and at {@code 7003217a9} that MAP branch shed
 * envelope keys from the tail — {@code data} included — so adding ordinary rows DID reach a zero-row
 * answer on the branch production actually takes (399 of 1,000 instances on the pinned IQLoc slice).
 * The list pin was true and irrelevant. {@link #theZeroRowAnswerIsUnreachableByAddingRowsOnTheMapShapeTheToolActuallyServes}
 * pins the same property on the production shape; it is RED on the merge base (recorded in
 * {@code specs/387-truncated-response-drops-data-key/measurement/364-pin-red-on-base.md}) and green
 * once the row-carrying branch exists. The four list cases are kept byte-for-byte.
 *
 * <p><b>What this suite is NOT.</b> It exercises no line of feature 364 — every case drives the
 * pre-existing {@link McpResponseTruncator} over hand-built rows, and all four would pass unchanged
 * on the merge base. No single-line change to any of this feature's production files can make it
 * fail. It is a <i>characterisation</i> pin on the behaviour FR-006a relies on, deliberately kept
 * because that reliance is otherwise an unchecked assumption in a contract — and it must not be
 * counted as coverage of the additive path, which lives in
 * {@code AppendixWindowServiceTest}. The fresh-Opus final review flagged the earlier wording, which
 * read as if it were.
 */
class AppendixWindowGatewayCeilingTest {

    private final McpResponseTruncator truncator = new McpResponseTruncator(new McpResponseSizer());

    /** The REAL descriptor, so the ceiling under test is the shipped 65,536 and not a stand-in. */
    private static PluginToolDescriptor searchDescriptor() {
        return new SearchArtifactsTool().descriptor();
    }

    @Test
    @DisplayName("the shipped search_artifacts ceiling is 65,536 — the number FR-006a is written against")
    void theGatewayCeilingIsWhatTheSpecSays() {
        assertThat(searchDescriptor().maxResponseSize()).isEqualTo(65_536);
    }

    @Test
    @DisplayName("an over-large additive-shaped page is TRUNCATED, never answered with zero rows")
    void anOverLargeAdditivePageKeepsItsLeadingRows() {
        // 46 rows is the largest additive page measured on the roster (`evidence/cost.md`), padded
        // so the whole collection comfortably exceeds 65,536 bytes.
        List<Map<String, Object>> page = rows(46, 4_000);

        Object enforced = truncator.enforce(searchDescriptor(), page);

        McpBoundedToolResponse response = (McpBoundedToolResponse) enforced;
        List<?> kept = (List<?>) response.result();
        assertThat(kept)
                .as("a long page must degrade to a shorter one, never to nothing")
                .isNotEmpty();
        // Exact, not merely non-empty: the kept rows are the LEADING prefix, in order, so the first
        // maxResults rows survive a gateway trim exactly as they survive the in-path one.
        assertThat(kept).isEqualTo(page.subList(0, kept.size()));
        assertThat(response.truncation().reason()).isEqualTo("response_too_large");
        assertThat(response.truncation().droppedResults()).isEqualTo(page.size() - kept.size());
    }

    @Test
    @DisplayName("a page that fits is returned untouched — the ceiling is inert at realistic sizes")
    void aRealisticAdditivePageIsNotTouchedAtAll() {
        // The measured worst case on the roster is 17,445 bytes, roughly a quarter of the ceiling.
        // So the gateway leg of FR-006a is not merely handled — on this corpus it never engages, and
        // saying which of those two is true matters when reading the zero degraded responses.
        List<Map<String, Object>> page = rows(46, 250);

        Object enforced = truncator.enforce(searchDescriptor(), page);

        assertThat(enforced).isSameAs(page);
    }

    @Test
    @DisplayName("zero rows come from ONE oversized row, never from many ordinary ones")
    void theZeroRowAnswerIsUnreachableByAddingRows() {
        // The distinction FR-006a rests on. Adding rows cannot produce `first_item_too_large`, so
        // the additive extension cannot be what causes a zero-row gateway answer; only a single
        // row larger than the whole ceiling can, and that is a pre-existing path this feature
        // neither improves nor worsens.
        List<Map<String, Object>> oneHugeRow = rows(1, 70_000);

        McpBoundedToolResponse response =
                (McpBoundedToolResponse) truncator.enforce(searchDescriptor(), oneHugeRow);

        assertThat((List<?>) response.result()).isEmpty();
        assertThat(response.truncation().reason()).isEqualTo("first_item_too_large");
    }

    @Test
    @DisplayName("feature 387: zero rows are unreachable by adding rows on the MAP shape the tool actually serves")
    void theZeroRowAnswerIsUnreachableByAddingRowsOnTheMapShapeTheToolActuallyServes() {
        // 400 ordinary rows of 4,000 bytes inside the real envelope keys — far over 65,536.
        Map<String, Object> page = RowCarryingPages.search(400, 4_000);
        List<Map<String, Object>> rows = RowCarryingPages.rowsOf(page);

        Object enforced = truncator.enforce(searchDescriptor(), page);

        assertThat(enforced).as("served page-shaped, not as a wrapper").isInstanceOf(Map.class);
        Map<?, ?> served = (Map<?, ?>) enforced;
        List<?> kept = (List<?>) served.get("data");
        assertThat(kept).as("a long page must degrade to a shorter one, never to nothing").isNotEmpty();
        assertThat(kept).isEqualTo(rows.subList(0, kept.size()));
        McpTruncationMetadata truncation = (McpTruncationMetadata) served.get("truncation");
        assertThat(truncation.reason()).isEqualTo("response_too_large");
        assertThat(truncation.droppedResults()).isEqualTo(400 - kept.size());
    }

    private static List<Map<String, Object>> rows(int count, int padding) {
        List<Map<String, Object>> page = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("artifactId", "java.class:Row" + i);
            row.put("rank", i + 1);
            row.put("matchPhase", i % 3 == 0 ? "GRAPH" : "BM25");
            row.put("explanation", "x".repeat(padding));
            page.add(row);
        }
        return page;
    }
}
