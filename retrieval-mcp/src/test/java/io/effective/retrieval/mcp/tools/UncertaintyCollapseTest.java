package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (US2 / T018) — {@link UncertaintyPayload#toStructureStandardPayload(UncertaintyView)} emits the
 * COLLAPSED {@code {count, byReason}} shape sourced from {@link UncertaintyView#byReason()} (count-DESC,
 * reason-ASC) with NO enumerated {@code heuristicLinks}/{@code unpinnedCalls} keys and
 * {@code count == sum(byReason.count)}; the FULL payload retains the enumerated shape; a CLEAN view yields no
 * collapsed block (null → the caller falls back to the clean shape, FR-014).
 */
class UncertaintyCollapseTest {

    /** A non-clean view whose byReason was computed over the FULL population (count 3 > 2 enumerated links). */
    private static UncertaintyView nonCleanView() {
        return new UncertaintyView(false, 3, 0,
                List.of(new UncertaintyView.Link("a", "b", "calls/strategyA"),
                        new UncertaintyView.Link("a", "c", "calls/strategyA")),
                List.of(), 0, List.of(), true, 1, "uncertainty@after=a|c", "note",
                List.of(new UncertaintyView.ReasonCount("calls/strategyA", 2),
                        new UncertaintyView.ReasonCount("calls/strategyB", 1)));
    }

    @Test
    void standardCollapseEmitsCountAndByReasonOnlyWithCountEqualToSumUnderTheCap() {
        Map<String, Object> collapsed = UncertaintyPayload.toStructureStandardPayload(nonCleanView());

        // Under the cap (no omission), count == byReasonTotal == sum(byReason.count) and NO omitted key.
        assertThat(collapsed).containsOnlyKeys("count", "byReason");
        assertThat(collapsed.get("count")).isEqualTo(3);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byReason = (List<Map<String, Object>>) collapsed.get("byReason");
        assertThat(byReason).containsExactly(
                Map.of("reason", "calls/strategyA", "count", 2),
                Map.of("reason", "calls/strategyB", "count", 1));
        int sum = byReason.stream().mapToInt(r -> (int) r.get("count")).sum();
        assertThat(sum).isEqualTo(collapsed.get("count"));
        // NO enumerated keys leak into the collapsed shape.
        assertThat(collapsed).doesNotContainKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
    }

    @Test
    void standardCollapseCountSourcedFromTruePopulationNotCappedSumWhenByReasonOverflows() {
        // O2 (post-impl): when >20 distinct reasons forced the byReason cap, count MUST be the TRUE population
        // (byReasonTotal), NOT the capped byReason sum, and byReasonOmittedCount surfaces the honest overflow.
        UncertaintyView overflow = overflowView();

        Map<String, Object> collapsed = UncertaintyPayload.toStructureStandardPayload(overflow);

        assertThat(collapsed).containsOnlyKeys("count", "byReason", "byReasonOmittedCount");
        // true population = 21; capped byReason holds 20 buckets summing to 20 (< 21).
        assertThat(collapsed.get("count")).isEqualTo(21);
        assertThat(collapsed.get("byReasonOmittedCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byReason = (List<Map<String, Object>>) collapsed.get("byReason");
        assertThat(byReason).hasSize(20);
        int cappedSum = byReason.stream().mapToInt(r -> (int) r.get("count")).sum();
        assertThat(cappedSum).isEqualTo(20);
        // The honesty invariant: count strictly exceeds the capped sum (it would under-report at 20 otherwise).
        assertThat((int) collapsed.get("count")).isGreaterThan(cappedSum);
    }

    /** A view with 20 byReason buckets (count 1 each) but a TRUE population of 21 and 1 omitted distinct reason. */
    private static UncertaintyView overflowView() {
        List<UncertaintyView.ReasonCount> byReason = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            byReason.add(new UncertaintyView.ReasonCount("reason-" + i, 1));
        }
        return new UncertaintyView(false, 21, 0, List.of(), List.of(), 0, List.of(), true, 1,
                "uncertainty@after=x|y", "note", List.copyOf(byReason), 21, 1);
    }

    @Test
    void fullPayloadRetainsEnumeratedShape() {
        Map<String, Object> full = UncertaintyPayload.toPayload(nonCleanView());

        assertThat(full).containsKeys("clean", "heuristicLinkCount", "inferredLinkCount", "heuristicLinks",
                "unpinnedCalls", "interfaceDispatchCount", "truncated", "omittedCount", "followupHandle", "note");
        assertThat(full).doesNotContainKey("byReason");
        @SuppressWarnings("unchecked")
        List<Object> heuristicLinks = (List<Object>) full.get("heuristicLinks");
        assertThat(heuristicLinks).hasSize(2);
    }

    @Test
    void cleanViewYieldsNoCollapsedBlock() {
        UncertaintyView clean = new UncertaintyView(true, 0, 0, List.of(), List.of(), 0, List.of(), false, 0,
                null, null, List.of());

        assertThat(UncertaintyPayload.toStructureStandardPayload(clean)).isNull();
        assertThat(UncertaintyPayload.toStructureStandardPayload(null)).isNull();
    }
}
