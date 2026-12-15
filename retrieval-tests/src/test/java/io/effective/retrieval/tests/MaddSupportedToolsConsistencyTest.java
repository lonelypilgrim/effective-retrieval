package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.RegisteredToolRoster;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 186 (FR-005..007, US2): durable consistency guard. Every {@code SUPPORTED_TOOLS} entry MUST
 * be a member of the registered full-tier roster ({@link RegisteredToolRoster#full()}, read from the gateway;
 * feature 441 replaced the hand-maintained {@code toolNames()} list, which was 6 tools short),
 * mirroring the Feature 176 {@code Layer1GrammarConsistencyTest} precedent. This converts the one-time
 * 186 reconcile into a permanent invariant: a future tool rename that orphans an allow-list entry fails
 * the build with the offending name(s) instead of silently producing an inert allow-list entry.
 *
 * <p>The negative case (US2-2 / IM-1) is a TEST-LOCAL set-difference over a fabricated set — NOT a new
 * production method. The production allow-list stays a plain {@code Set.of(...)}; the guard is pure test
 * logic computing {@code SUPPORTED_TOOLS \ registered} in {@link #offenders}.
 */
class MaddSupportedToolsConsistencyTest {

    private static final Set<String> DEAD_PRE176_TRACE_NAMES =
            Set.of("trace_path", "trace_from_entrypoint", "trace_from_table");

    /** FR-005: every supported tool is a live tool name; the failure message NAMES each offender. */
    @Test
    void everySupportedToolIsALiveToolName() {
        Set<String> offenders = offenders(MaddDeliveryDecision.SUPPORTED_TOOLS, RegisteredToolRoster.full());
        assertThat(offenders)
                .as("SUPPORTED_TOOLS entries absent from the registered tool roster: %s", offenders)
                .isEmpty();
    }

    /** Feature 441: the six tools the retired hand list omitted are live, so naming them is not an offence. */
    @Test
    void theSixFormerlyUnlistedToolsAreRecognisedAsLive() {
        Set<String> formerlyMissed = Set.of("assemble_review_context", "check_facts", "get_tool_docs",
                "query_graph", "read_cached_result", "resolve_symbol");
        assertThat(offenders(formerlyMissed, RegisteredToolRoster.full())).isEmpty();
    }

    /** Feature 441 (FR-007): a planted supported entry outside the registered roster is named. */
    @Test
    void aPlantedEntryOutsideTheRosterIsNamed() {
        Set<String> planted = new TreeSet<>(MaddDeliveryDecision.SUPPORTED_TOOLS);
        planted.add("planted_tool");
        assertThat(offenders(planted, RegisteredToolRoster.full())).containsExactly("planted_tool");
    }

    /** {@code candidates \ registered}, sorted: the entries that name no registered tool. */
    static Set<String> offenders(Set<String> candidates, Set<String> registered) {
        Set<String> offenders = new TreeSet<>(candidates);
        offenders.removeAll(registered);
        return offenders;
    }

    /**
     * FR-006 / US2-2 (IM-1): the same set-difference logic flags a non-live entry. We fabricate a set
     * that contains a known dead name and assert the difference against the live surface is NON-empty and
     * names the offender — proving the guard would catch a reintroduced pre-rename name. NO production
     * method is added; this is pure test-local logic.
     */
    @Test
    void negativeFabricatedDeadNameIsFlaggedBySetDifference() {
        Set<String> fabricated = new TreeSet<>(MaddDeliveryDecision.SUPPORTED_TOOLS);
        fabricated.add("trace_path"); // reintroduce a dead pre-176 name.

        assertThat(offenders(fabricated, RegisteredToolRoster.full())).containsExactly("trace_path");
    }

    /**
     * FR-006-3 / SC-001: none of the three removed dead pre-176 trace names remain, and BOTH live trace
     * tools are present, so a regression that reintroduces a pre-rename name (even if the live surface
     * later changes) is caught.
     */
    @Test
    void deadPre176TraceNamesAreAbsentAndLiveTraceToolsArePresent() {
        assertThat(MaddDeliveryDecision.SUPPORTED_TOOLS)
                .as("dead pre-176 trace names must be gone")
                .doesNotContainAnyElementsOf(DEAD_PRE176_TRACE_NAMES);
        assertThat(MaddDeliveryDecision.SUPPORTED_TOOLS)
                .as("live trace tools must be allow-listed")
                .contains("traverse", "trace_boundary_flow");
    }

    /**
     * Post-impl critique (membership gap): the subset guard alone would NOT catch an accidental DROP of a
     * supported tool (e.g. {@code assemble_related_context}) — a smaller set is still a subset of the live
     * surface. Pin the EXACT reconciled membership so a silent drop OR an unintended addition fails the
     * build. Each of the 11 is independently verified live by {@link #everySupportedToolIsALiveToolName()}.
     * Feature 191 added {@code find_unreferenced} (the 10th; ANALYSIS.md R1 re-point); feature 193 added
     * {@code explain_stack_trace} (the 11th).
     */
    @Test
    void supportedToolsIsExactlyTheTwelveReconciledNames() {
        assertThat(MaddDeliveryDecision.SUPPORTED_TOOLS)
                .containsExactlyInAnyOrder(
                        "search_artifacts",
                        "search_source",
                        "impact",
                        "describe_artifact_structure",
                        "recommend_tests",
                        "assemble_fix_context",
                        "assemble_related_context",
                        "traverse",
                        "trace_boundary_flow",
                        "find_unreferenced", // Feature 191.
                        "explain_stack_trace", // Feature 193.
                        "get_test_coverage"); // Feature 544, explicit opt-in only.
    }
}
