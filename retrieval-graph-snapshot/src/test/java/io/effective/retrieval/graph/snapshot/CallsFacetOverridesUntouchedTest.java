package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMay;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.overrides;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Member;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Mode;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Role;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.UnionResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343, SC-005 + FR-012 — {@code includeMay} is NOT a blast-radius control over the polymorphic
 * union.
 *
 * <p>ROADMAP #170's motivating example is a 53-candidate virtual fan-out, and the natural (wrong) fix is to
 * wire {@code includeMay} into {@code overridesPermitted}. That fan-out comes from {@code overrides} edges
 * walked at query time, not from {@code calls} fields, so a fields filter on {@code calls} cannot and must
 * not shrink it. This class is the falsifier for anyone who tries.
 *
 * <p>The second case is the subtler one: a node that BOTH overrides M and {@code may}-calls M must remain a
 * DOWN_OVERRIDE member rather than being promoted back to CALLER through the up-front
 * {@code directCallerConfidence} map. Filtering only the neighbor loop passes the first case and fails this.
 */
class CallsFacetOverridesUntouchedTest {

    private static final String SUBJECT = "m:Svc#handle";
    private static final int BUDGET = GraphTraversalService.DEFAULT_MAX_VISITED_NODES;

    private final PolymorphicCallerUnion union = new PolymorphicCallerUnion();

    @Test
    @DisplayName("SC-005: dependents reachable ONLY through overrides survive includeMay = false")
    void overridesOnlyDependentsSurviveTheDefaultFilter() {
        //   Impl#handle    --overrides--> Svc#handle       (the override method itself)
        //   ImplCaller     --must-------> Impl#handle      (its caller, reached via the override waypoint)
        //   MayCaller      --may--------> Svc#handle       (a direct `may` caller — this one IS dropped)
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#handle", SUBJECT),
                directMust("m:ImplCaller", "m:Impl#handle"),
                directMay("m:MayCaller", SUBJECT)));

        UnionResult defaulted = union.compute(snapshot, SUBJECT, Mode.IMPACT, 8, BUDGET, Set.of(),
                CallsFacetPolicy.defaults());

        assertThat(ids(defaulted))
                .as("the override METHOD and the caller behind it are overrides-driven members; a `calls` "
                        + "fields filter has no authority over them")
                .contains("m:Impl#handle", "m:ImplCaller");
        assertThat(ids(defaulted))
                .as("the direct `may` caller is the only thing the default drops")
                .doesNotContain("m:MayCaller");

        // Anti-vacuity witness at IDENTICAL depth and budget.
        UnionResult widened = union.compute(snapshot, SUBJECT, Mode.IMPACT, 8, BUDGET, Set.of(),
                new CallsFacetPolicy(true, true));
        assertThat(ids(widened)).contains("m:Impl#handle", "m:ImplCaller", "m:MayCaller");
    }

    @Test
    @DisplayName("SC-005: the overrides membership set is byte-identical across all four postures")
    void overridesMembershipIsInvariantAcrossEveryPosture() {
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#handle", SUBJECT),
                overrides("m:Deeper#handle", "m:Impl#handle"),
                overrides(SUBJECT, "m:Super#handle"),
                directMay("m:MayCaller", SUBJECT)));

        List<String> baseline = null;
        for (CallsFacetPolicy policy : List.of(new CallsFacetPolicy(false, false),
                new CallsFacetPolicy(true, false), new CallsFacetPolicy(false, true),
                new CallsFacetPolicy(true, true))) {
            List<String> overrideMembers = union.compute(snapshot, SUBJECT, Mode.IMPACT, 8, BUDGET,
                            Set.of(), policy).members().stream()
                    .filter(m -> m.role() != Role.CALLER)
                    .map(Member::artifactId)
                    .toList();
            if (baseline == null) {
                baseline = overrideMembers;
            }
            assertThat(overrideMembers)
                    .as("overrides membership under policy %s", policy)
                    .isEqualTo(baseline);
        }
        assertThat(baseline).containsExactly("m:Deeper#handle", "m:Impl#handle", "m:Super#handle");
    }

    @Test
    @DisplayName("a node that overrides M and `may`-calls M stays DOWN_OVERRIDE, not promoted to CALLER")
    void dualPathNodeIsNotPromotedBackThroughTheDirectCallerMap() {
        // This is the case that requires BOTH union `calls` loops to be gated. The neighbor loop drops the
        // `may` edge; the up-front directCallerConfidence map — read in assemble() to override the BFS role
        // — would put it straight back as a CALLER with via=calls if it were left unfiltered.
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Dual#handle", SUBJECT),
                directMay("m:Dual#handle", SUBJECT)));

        UnionResult defaulted = union.compute(snapshot, SUBJECT, Mode.IMPACT, 8, BUDGET, Set.of(),
                CallsFacetPolicy.defaults());
        Member dual = member(defaulted, "m:Dual#handle");

        assertThat(dual.role()).isEqualTo(Role.DOWN_OVERRIDE);
        assertThat(dual.via())
                .as("via must report the path that actually survived — overrides, not the dropped calls edge")
                .isEqualTo("overrides");

        // Widened at identical bounds: the direct `calls` path wins again, exactly as before this feature.
        Member widenedDual = member(union.compute(snapshot, SUBJECT, Mode.IMPACT, 8, BUDGET, Set.of(),
                new CallsFacetPolicy(true, true)), "m:Dual#handle");
        assertThat(widenedDual.role()).isEqualTo(Role.CALLER);
        assertThat(widenedDual.via()).isEqualTo("calls");
    }

    @Test
    @DisplayName("CALLER_ENUMERATION: a dual-path node vanishes entirely when its only calls edge is dropped")
    void dualPathNodeIsNotACallerUnderCallerEnumeration() {
        // Same fixture, the `traverse` REVERSE surface. Override methods are waypoints, not members, so a
        // node whose ONLY calls edge was filtered is simply not a caller any more.
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Dual#handle", SUBJECT),
                directMay("m:Dual#handle", SUBJECT)));

        assertThat(ids(union.compute(snapshot, SUBJECT, Mode.CALLER_ENUMERATION, 8, BUDGET, Set.of(),
                CallsFacetPolicy.defaults()))).isEmpty();
        assertThat(ids(union.compute(snapshot, SUBJECT, Mode.CALLER_ENUMERATION, 8, BUDGET, Set.of(),
                new CallsFacetPolicy(true, true)))).containsExactly("m:Dual#handle");
    }

    private static Member member(UnionResult result, String id) {
        return result.members().stream().filter(m -> m.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no member " + id + " in " + ids(result)));
    }

    private static List<String> ids(UnionResult result) {
        return result.members().stream().map(Member::artifactId).toList();
    }
}
