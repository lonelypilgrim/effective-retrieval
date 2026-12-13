package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Feature 316: the connect-time instructions renderer.
 *
 * <p>The suite is organised around FR-004's TOTAL ORDER rather than around individual states,
 * because the classes overlap by construction and precedence is the actual contract.
 */
class AgentInstructionsTest {

    private static final String ROOT = "/srv/projects/demo";

    private static IndexingValidationSummary summary(int artifactCount) {
        return new IndexingValidationSummary(
                "gen-1", "gen-1", "gen-1", GenerationFreshnessState.CURRENT, 10L,
                List.of("java-source"), artifactCount, Map.of(), 0, 0, Map.of(), Map.of(),
                List.of(), Map.of(), false,
                new IndexingValidationSummary.Truncation(1, 0, 0, 0, "none"), List.of());
    }

    /** A terminal (not-in-progress) status for {@code root} with the given freshness and summary. */
    private static RetrievalStatus status(String root, String freshness, IndexingValidationSummary summary) {
        return RetrievalStatus.async("SUCCEEDED", root, "job-1", "gen-1", "gen-1", freshness,
                Instant.parse("2026-08-08T00:00:00Z"), Instant.parse("2026-08-08T00:00:01Z"),
                Instant.parse("2026-08-08T00:00:02Z"), 0, 5L, List.of(), summary);
    }

    private static RetrievalStatus inProgress(String state, String freshness,
                                              IndexingValidationSummary summary) {
        return RetrievalStatus.async(state, ROOT, "job-1", "gen-1", "gen-1", freshness,
                Instant.parse("2026-08-08T00:00:00Z"), Instant.parse("2026-08-08T00:00:01Z"),
                null, 0, 5L, List.of(), summary);
    }

    private static String render(RetrievalStatus status) {
        return AgentInstructions.text(status);
    }

    /**
     * The state block alone. Read from production rather than parsed out of the rendered string:
     * the doctrine contains blank lines, so splitting on one is ambiguous.
     */
    private static String stateBlock(RetrievalStatus status) {
        return AgentInstructions.stateText(status);
    }

    // ---------------------------------------------------------------- doctrine

    @Nested
    class Doctrine {

        @Test
        void teaches_the_search_then_fragment_then_cite_loop() {
            String text = AgentInstructions.text();
            assertThat(text)
                    .contains("search_artifacts")
                    .contains("get_code_fragment")
                    .contains("get_tool_docs")
                    .contains("Ranked hit lists and snippets are leads, not answers");
        }

        @Test
        void never_names_a_tool_that_does_not_exist() {
            // Feature 176 merged index_status into manage_project_index, so the old name resolves
            // to nothing. Guidance an agent cannot execute is worse than none (FR-007's own rule),
            // and this shipped once already.
            for (RetrievalStatus fixture : allClassFixtures().values()) {
                assertThat(render(fixture))
                        .as("no state class may name the retired index_status tool")
                        .doesNotContain("index_status");
            }
        }

        @Test
        void does_not_claim_embeddings_or_general_markdown_search() {
            // US2 AS2: both are standing "do not re-litigate" boundaries for this server, and both
            // are the kind of claim a rewrite could introduce without anyone noticing.
            String text = AgentInstructions.text();
            assertThat(text).contains("No embeddings on the fact path.");
            assertThat(text).contains("Out of scope for this server: general markdown, wiki or notes search.");
            assertThat(text).doesNotContain("embedding search");
            assertThat(text).doesNotContain("semantic search");
        }

        @Test
        void doctrine_is_present_on_every_class_including_the_unavailable_one() {
            for (RetrievalStatus candidate : allClassFixtures().values()) {
                assertThat(render(candidate)).contains("get_code_fragment");
            }
        }
    }

    // ------------------------------------------------------- per-class markers

    /** One representative status per FR-004 class. Class 1 is represented by {@code null}. */
    private static java.util.LinkedHashMap<AgentInstructions.StateClass, RetrievalStatus> allClassFixtures() {
        java.util.LinkedHashMap<AgentInstructions.StateClass, RetrievalStatus> fixtures =
                new java.util.LinkedHashMap<>();
        fixtures.put(AgentInstructions.StateClass.UNAVAILABLE, null);
        fixtures.put(AgentInstructions.StateClass.UNBOUND, status(null, "NOT_INDEXED", null));
        fixtures.put(AgentInstructions.StateClass.IN_PROGRESS, inProgress("RUNNING", "FRESH", null));
        fixtures.put(AgentInstructions.StateClass.INCOMPATIBLE_INDEX,
                status(ROOT, "INCOMPATIBLE", summary(12)));
        fixtures.put(AgentInstructions.StateClass.NOT_INDEXED_STATE,
                status(ROOT, "NOT_INDEXED", null));
        fixtures.put(AgentInstructions.StateClass.UNRECOGNIZED,
                status(ROOT, "PARTIAL", summary(12)));
        // Feature 345 (FR-027): the eleventh class. This exhaustiveness guard is what made adding it a
        // deliberate act rather than a silent one — it is the SC-001 set enumeration doing its job.
        fixtures.put(AgentInstructions.StateClass.INVALID_COVERAGE, status(ROOT, "INVALID", null));
        fixtures.put(AgentInstructions.StateClass.COUNT_UNKNOWN, status(ROOT, "FRESH", null));
        fixtures.put(AgentInstructions.StateClass.ZERO_ARTIFACTS, status(ROOT, "FRESH", summary(0)));
        fixtures.put(AgentInstructions.StateClass.STALE_INDEX, status(ROOT, "STALE", summary(7)));
        fixtures.put(AgentInstructions.StateClass.READY, status(ROOT, "FRESH", summary(46_000)));
        return fixtures;
    }

    @Test
    void every_state_class_has_a_fixture() {
        // SC-001 is a SET enumeration, not a sample: adding an eleventh class without a fixture
        // must fail here rather than shipping untested.
        assertThat(allClassFixtures().keySet())
                .containsExactlyInAnyOrderElementsOf(EnumSet.allOf(AgentInstructions.StateClass.class));
    }

    @Test
    void each_fixture_classifies_as_its_own_class() {
        allClassFixtures().forEach((expected, fixture) ->
                assertThat(AgentInstructions.classify(fixture)).as("fixture for %s", expected).isEqualTo(expected));
    }

    @Test
    void class_1_unavailable_states_the_gap_and_fabricates_nothing() {
        String text = AgentInstructions.text(null);
        assertThat(text).contains(AgentInstructions.UNAVAILABLE_LINE);
        assertThat(text).doesNotContain(AgentInstructions.NOT_READY);
        assertThat(text).doesNotContain(ROOT);
        // Scoped to the state block: the DOCTRINE legitimately names `search_artifacts`, so a
        // whole-string ban on "artifacts" false-reds on correct output. What must be absent is a
        // fabricated count or freshness in the part of the text that reports state.
        String block = stateBlock(null);
        assertThat(block).doesNotContain("artifacts");
        assertThat(block).doesNotContain("freshness");
    }

    @Test
    void class_2_unbound_refuses_and_offers_the_plain_remediation() {
        String text = render(status(null, "NOT_INDEXED", null));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION_FORCE);
    }

    @Test
    void class_2_unbound_says_right_now_and_never_claims_permanent_inability() {
        // FR-011b. A later read may still auto-bind (features 107/175), so a permanent-sounding
        // unbound claim is its own fabrication.
        String block = stateBlock(status(null, "NOT_INDEXED", null));
        assertThat(block).contains(AgentInstructions.RIGHT_NOW);
        // Scoped to the state block on purpose: the doctrine legitimately says "never invent
        // structure", so a whole-string ban on "never" would false-red on correct output.
        assertThat(block)
                .doesNotContain("cannot bind")
                .doesNotContain("no project exists")
                .doesNotContain("will never");
    }

    @Test
    void class_3_in_progress_polls_and_offers_no_remediation_command() {
        String text = render(inProgress("RUNNING", "FRESH", null));
        assertThat(text).contains("indexing is in progress");
        assertThat(text).contains(AgentInstructions.POLL);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION);
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
    }

    @Test
    void class_3_never_reports_zero_when_the_running_job_carries_no_summary() {
        // The async RUNNING state carries a null summary; rendering "0 artifacts" here would send
        // an agent to re-run an index that is already running.
        String text = render(inProgress("ACCEPTED", "FRESH", null));
        assertThat(text).contains("not known until the run completes");
        assertThat(text).doesNotContain("0 artifacts");
    }

    @Test
    void class_4_incompatible_is_not_ready_and_forces_the_rebuild() {
        String text = render(status(ROOT, "INCOMPATIBLE", summary(12)));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION_FORCE);
    }

    @Test
    void class_5_not_indexed_uses_the_plain_form() {
        String text = render(status(ROOT, "NOT_INDEXED", null));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION_FORCE);
    }

    @Test
    void class_6_unrecognized_freshness_fails_closed() {
        String text = render(status(ROOT, "PARTIAL", summary(12)));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION_FORCE);
    }

    @Test
    void class_6_beats_class_7_so_an_unknown_value_with_no_summary_is_never_called_usable() {
        // The ordering bug this test exists for: with COUNT_UNKNOWN evaluated first, an
        // unrecognized freshness arriving with a null summary rendered as usable-with-unknown-count.
        RetrievalStatus unknownAndUncounted = status(ROOT, "SOMETHING_NEW", null);
        assertThat(AgentInstructions.classify(unknownAndUncounted))
                .isEqualTo(AgentInstructions.StateClass.UNRECOGNIZED);
        assertThat(render(unknownAndUncounted)).contains(AgentInstructions.NOT_READY);
    }

    @Test
    void class_7_count_unknown_reports_freshness_and_never_zero() {
        String text = render(status(ROOT, "FRESH", null));
        assertThat(text).contains("artifact count unknown");
        assertThat(text).contains("freshness FRESH");
        assertThat(text).doesNotContain("0 artifacts");
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION);
    }

    @Test
    void class_7_still_warns_about_lag_when_the_uncounted_index_is_stale() {
        // FR-005b: suppressing freshness here would hide a real staleness signal behind an
        // unrelated gap in the summary.
        String text = render(status(ROOT, "STALE", null));
        assertThat(text).contains("artifact count unknown");
        assertThat(text).contains("freshness STALE");
        assertThat(text).contains(AgentInstructions.LAG_WARNING);
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
    }

    @Test
    void class_8_zero_artifacts_is_the_failure_this_feature_exists_to_stop() {
        String text = render(status(ROOT, "FRESH", summary(0)));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains("0 artifacts");
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION_FORCE);
    }

    @Test
    void class_8_catches_a_stale_empty_index_too() {
        // Class 8 keys on the COUNT alone: a stale empty index is no more answerable than a fresh one.
        assertThat(AgentInstructions.classify(status(ROOT, "STALE", summary(0))))
                .isEqualTo(AgentInstructions.StateClass.ZERO_ARTIFACTS);
    }

    @Test
    void class_9_stale_warns_without_refusing() {
        String text = render(status(ROOT, "STALE", summary(7)));
        assertThat(text).contains("7 artifacts");
        assertThat(text).contains("freshness STALE");
        assertThat(text).contains(AgentInstructions.LAG_WARNING);
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
        assertThat(text).doesNotContain(AgentInstructions.NOT_READY);
    }

    @Test
    void class_10_ready_reports_root_count_and_freshness() {
        String text = render(status(ROOT, "FRESH", summary(46_000)));
        assertThat(text).contains(ROOT);
        assertThat(text).contains("46000 artifacts");
        assertThat(text).contains("freshness FRESH");
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
        assertThat(text).doesNotContain(AgentInstructions.NOT_READY);
    }

    // ------------------------------------------------------- precedence matrix

    @Test
    void precedence_matrix_resolves_every_overlapping_combination_to_exactly_one_class() {
        // SC-001a. The axes are chosen so that every cell satisfies at least two class conditions;
        // the total order is what makes the outcome single-valued.
        List<String> states = List.of("ACCEPTED", "RUNNING", "SUCCEEDED");
        List<String> freshnesses = List.of("INCOMPATIBLE", "NOT_INDEXED", "STALE", "FRESH", "PARTIAL");
        List<IndexingValidationSummary> summaries =
                java.util.Arrays.asList(null, summary(0), summary(9));

        int cells = 0;
        for (String state : states) {
            for (String freshness : freshnesses) {
                for (IndexingValidationSummary sum : summaries) {
                    RetrievalStatus candidate = RetrievalStatus.async(state, ROOT, "job", "gen", "gen",
                            freshness, null, null, null, 0, 0L, List.of(), sum);
                    AgentInstructions.StateClass actual = AgentInstructions.classify(candidate);
                    assertThat(actual).as("state=%s freshness=%s summary=%s", state, freshness, sum)
                            .isEqualTo(expectedClass(state, freshness, sum));
                    cells++;
                }
            }
        }
        assertThat(cells).isEqualTo(45);
    }

    /** The FR-004 order, restated independently of the production switch. */
    private static AgentInstructions.StateClass expectedClass(
            String state, String freshness, IndexingValidationSummary summary) {
        if ("ACCEPTED".equals(state) || "RUNNING".equals(state)) {
            return AgentInstructions.StateClass.IN_PROGRESS;
        }
        if ("INCOMPATIBLE".equals(freshness)) {
            return AgentInstructions.StateClass.INCOMPATIBLE_INDEX;
        }
        if ("NOT_INDEXED".equals(freshness)) {
            return AgentInstructions.StateClass.NOT_INDEXED_STATE;
        }
        if (!"FRESH".equals(freshness) && !"STALE".equals(freshness)) {
            return AgentInstructions.StateClass.UNRECOGNIZED;
        }
        if (summary == null) {
            return AgentInstructions.StateClass.COUNT_UNKNOWN;
        }
        if (summary.artifactCount() == 0) {
            return AgentInstructions.StateClass.ZERO_ARTIFACTS;
        }
        return "STALE".equals(freshness)
                ? AgentInstructions.StateClass.STALE_INDEX
                : AgentInstructions.StateClass.READY;
    }

    // The matrix oracle above restates the FR-004 order, so a shared misunderstanding could make
    // oracle and production agree while both are wrong. These spot checks are written against the
    // rendered MARKERS instead — they would fail even if the oracle were wrong in the same way.

    @Test
    void in_progress_wins_over_incompatible_so_the_agent_is_told_to_poll_not_to_rebuild() {
        String text = render(inProgress("RUNNING", "INCOMPATIBLE", null));
        assertThat(text).contains(AgentInstructions.POLL);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION_FORCE);
        assertThat(text).doesNotContain(AgentInstructions.REFUSE);
    }

    @Test
    void unrecognized_freshness_with_no_summary_refuses_rather_than_reporting_unknown_count() {
        String text = render(status(ROOT, "SOMETHING_NEW", null));
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).doesNotContain("artifact count unknown");
    }

    @Test
    void zero_artifacts_wins_over_stale_so_an_empty_stale_index_is_not_called_usable() {
        String text = render(status(ROOT, "STALE", summary(0)));
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(AgentInstructions.REFUSE);
        assertThat(text).doesNotContain(AgentInstructions.LAG_WARNING);
    }

    @Test
    void a_blank_project_root_is_unbound_not_a_named_root() {
        // projectRoot can be blank as well as null; both mean "nothing to name".
        assertThat(AgentInstructions.classify(status("   ", "FRESH", summary(9))))
                .isEqualTo(AgentInstructions.StateClass.UNBOUND);
        assertThat(render(status("   ", "FRESH", summary(9)))).contains(AgentInstructions.RIGHT_NOW);
    }

    // ------------------------------------------------------------- determinism

    @Test
    void same_rendered_fields_produce_byte_identical_text() {
        // SC-002. Two statuses agreeing on root/class/count/freshness but differing in every
        // volatile field must render identically, or the frame's determinism contract is noise.
        RetrievalStatus first = RetrievalStatus.async("SUCCEEDED", ROOT, "job-A", "gen-A", "gen-A",
                "FRESH", Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:01Z"),
                Instant.parse("2026-01-01T00:00:02Z"), 1, 11L, List.of(), summary(5));
        RetrievalStatus second = RetrievalStatus.async("REUSED", ROOT, "job-B", "gen-B", "gen-B",
                "FRESH", Instant.parse("2026-12-31T23:59:00Z"), Instant.parse("2026-12-31T23:59:01Z"),
                Instant.parse("2026-12-31T23:59:02Z"), 9, 99L, List.of(), summary(5));

        assertThat(render(first)).isEqualTo(render(second));
    }

    @Test
    void volatile_status_fields_never_reach_the_text_on_any_class() {
        // FR-010 across the whole enum, not just READY: adding `jobId` to (say) the in-progress
        // lines would otherwise ship green, and the in-progress branch is the one that most
        // obviously invites a job identifier.
        allClassFixtures().forEach((stateClass, fixture) -> {
            if (fixture == null) {
                return; // class 1 has no status to leak from
            }
            assertThat(render(fixture)).as("volatile fields must not reach %s", stateClass)
                    .doesNotContain("job-1")
                    .doesNotContain("gen-1")
                    .doesNotContain("2026-08-08T00:00:00Z")
                    .doesNotContain("2026-08-08T00:00:02Z");
        });
    }

    @Test
    void every_class_renders_identically_for_two_statuses_differing_only_in_volatile_fields() {
        // The determinism contract is "same rendered status ⇒ same string". Asserting it only on
        // READY would let a volatile field leak into any of the other nine.
        allClassFixtures().forEach((stateClass, fixture) -> {
            if (fixture == null) {
                return;
            }
            RetrievalStatus twin = RetrievalStatus.async(fixture.state(), fixture.projectRoot(),
                    "OTHER-JOB", "OTHER-GEN", "OTHER-GEN", fixture.freshness(),
                    Instant.parse("2027-03-03T03:03:03Z"), Instant.parse("2027-03-03T03:03:04Z"),
                    Instant.parse("2027-03-03T03:03:05Z"), 42, 4242L,
                    List.of(), fixture.validationSummary());
            assertThat(render(twin)).as("volatile-only difference must not change %s", stateClass)
                    .isEqualTo(render(fixture));
        });
    }

    @Test
    void a_different_count_produces_different_text() {
        assertThat(render(status(ROOT, "FRESH", summary(5))))
                .isNotEqualTo(render(status(ROOT, "FRESH", summary(6))));
    }

    @Test
    void every_class_renders_a_non_empty_distinct_state_block() {
        Set<String> blocks = new java.util.HashSet<>();
        for (RetrievalStatus fixture : allClassFixtures().values()) {
            String block = stateBlock(fixture);
            assertThat(block).isNotBlank();
            blocks.add(block);
        }
        // Ten classes an agent cannot tell apart would defeat the point of having ten.
        assertThat(blocks).hasSize(AgentInstructions.StateClass.values().length);
    }
}
