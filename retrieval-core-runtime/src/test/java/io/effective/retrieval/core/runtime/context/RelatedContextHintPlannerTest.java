package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-035/FR-036) — planner ordering, cap, dedup, and the source-only / no-derivable-arg
 * predicates (complements the schema-validity integration test).
 */
class RelatedContextHintPlannerTest {

    private final RelatedContextHintPlanner planner = new RelatedContextHintPlanner();

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        Evidence ev = new Evidence("fixture", "src/X.java", 1, 2, "decl", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/X.java", fields, "fixture",
                "gen-1", List.of(ev));
    }

    private static RankedResource resource(Artifact a) {
        return new RankedResource(1, a.id(), a.kind(), a.name(), a.qualifiedName(), a.module(), a.producer(),
                100, "primary", null, List.of("why"), null, List.of(), List.of(), null);
    }

    @Test
    void hintsAreRankedAndCappedAtTheLimit() {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = planner.plan(RelatedIntent.MODIFY, method, List.of(resource(method)),
                false, true, "save", id -> method, id -> "cluster-1", 2);
        assertThat(hints).hasSize(2);
        assertThat(hints.get(0).rank()).isEqualTo(1);
        assertThat(hints.get(1).rank()).isEqualTo(2);
    }

    /**
     * Feature 372, T005 — the shared >=2-situation fixture. A one-situation fixture cannot
     * distinguish the FR-015 fix: {@code limit=1} emits one hint whether or not the limit is
     * honoured, so the pre-impl gate required this to carry at least two candidates.
     *
     * <p>{@code sourceOnly=true} contributes both {@code search_artifacts} and {@code search_source},
     * which is the smallest reliable way to exceed one.
     */
    private List<FollowUpHint> planWithAtLeastTwoSituations(int limit) {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        return planner.plan(RelatedIntent.UNDERSTAND, method, List.of(resource(method)),
                true, false, "save method", id -> method, id -> null, limit);
    }

    @Test
    void theFixtureItselfCarriesAtLeastTwoCandidates() {
        // A control on the control. If this fixture ever collapses to one situation, the zero-limit
        // test below would still pass while proving nothing -- the exact vacuity this feature exists
        // to remove, and the reason the gate rejected a "non-empty" fixture.
        assertThat(planWithAtLeastTwoSituations(20).size())
                .as("the zero-limit test is only meaningful against >= 2 candidate situations")
                .isGreaterThanOrEqualTo(2);
    }

    /**
     * Feature 372, FR-015 / T006 (TQ-008 control 7) — {@code followUpHintLimit=0} MUST return zero
     * hints. Before this feature {@code plan} appended the hint and only then tested the limit, so
     * {@code 0} broke at {@code 1 >= 0} having already emitted: output identical to {@code limit=1},
     * while {@code assemble_related_context.schema.json} advertises {@code minimum: 0}.
     *
     * <p>Deliberately NOT tested through the empty-situation path, which already returned zero
     * before the fix and would pass without it.
     */
    @Test
    void zeroLimitReturnsNoHints() {
        assertThat(planWithAtLeastTwoSituations(0))
                .as("the schema advertises minimum: 0, so 0 must mean 0")
                .isEmpty();
    }

    /**
     * O5 from the final review — the FR-015 loop change also altered behaviour for a NEGATIVE limit
     * (add-then-check emitted one hint; check-then-add emits none). {@code minimum: 0} in the schema
     * and {@code RelatedContextRequest.clamp(..., 0, 20, 8)} should keep a negative value unreachable
     * from the wire, but the planner is package-visible and the change was unpinned.
     */
    @Test
    void negativeLimitReturnsNoHints() {
        assertThat(planWithAtLeastTwoSituations(-1))
                .as("a negative limit is not reachable through the schema, but the planner must not "
                        + "silently emit on one either")
                .isEmpty();
    }

    @Test
    void oneLimitReturnsExactlyOneHint() {
        // SC-005's other half: 0 and 1 must be DISTINGUISHABLE. Before the fix both returned one.
        assertThat(planWithAtLeastTwoSituations(1)).hasSize(1);
    }

    @Test
    void sourceOnlyEmitsSearchHints() {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = planner.plan(RelatedIntent.UNDERSTAND, method, List.of(resource(method)),
                true, false, "save method", id -> method, id -> null, 20);
        assertThat(hints.stream().anyMatch(h -> h.tool().equals("search_artifacts"))).isTrue();
        assertThat(hints.stream().anyMatch(h -> h.tool().equals("search_source"))).isTrue();
    }

    @Test
    void noTraverseHintWhenPathsNotTruncated() {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = planner.plan(RelatedIntent.UNDERSTAND, method, List.of(resource(method)),
                false, false, "save", id -> method, id -> null, 20);
        assertThat(hints.stream().anyMatch(h -> h.tool().equals("traverse"))).isFalse();
    }

    @Test
    void noHintsForAnEmptyPacket() {
        List<FollowUpHint> hints = planner.plan(RelatedIntent.UNDERSTAND, null, List.of(),
                false, false, "", id -> null, id -> null, 8);
        assertThat(hints).isEmpty();
    }

    @Test
    void emittedHintsAreDeduplicated() {
        // two resources of the same method id would produce duplicate assemble_fix_context hints.
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = planner.plan(RelatedIntent.UNDERSTAND, method,
                List.of(resource(method), resource(method)), false, false, "save", id -> method, id -> null, 20);
        long fixContextHints = hints.stream().filter(h -> h.tool().equals("assemble_fix_context")).count();
        assertThat(fixContextHints).isEqualTo(1);
    }
}
