package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.calls;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 343, SC-010 — fail open, PER AXIS, on every {@code calls}-reading loop.
 *
 * <p>The named false green this exists to prevent: a filter written {@code "must".equals(band)} as the KEEP
 * test. That reads an ABSENT key as "not must" and drops the hop — silently zeroing blast radius on any
 * mixed-generation snapshot, which is the state every corpus is in between the schema bump and its next
 * full rebuild. The predicate is written as {@code equals} on the DROP labels for exactly this reason, and
 * the one-key-only rows below are what distinguish the two implementations.
 *
 * <p>Per-axis matters independently: a hop labelled only on {@code invocationForm} must NOT be treated as
 * labelled on {@code targetResolution}. A single-boolean "is this link labelled" gate would pass the
 * neither-key row and fail these.
 *
 * <p>The matrix is run against BOTH scoped-walk loops (seed ring and BFS ring) and BOTH union {@code calls}
 * loops (the up-front direct-caller map and the {@code expandsCalls} neighbor list) — four loops, because
 * filtering three of them is a hole you cannot see from the outside on a depth-1 fixture.
 */
class CallsFacetFailOpenMatrixTest {

    private static final String SUBJECT = "m:Subject#run";
    private static final String CALLER = "m:Caller";

    private final GraphTraversalService traversal = new GraphTraversalService();

    /**
     * The six SC-010 rows: (invocationForm, targetResolution, kept-by-default?).
     *
     * <p>Rows 2 and 3 are the ones no lane in the extractor can produce and the ones a missing null branch
     * fails on.
     */
    static List<Arguments> sc010Matrix() {
        return List.of(
                Arguments.of("absent", null, null, true),
                Arguments.of("form-only", "direct", null, true),
                Arguments.of("band-only", null, "must", true),
                Arguments.of("method-ref + absent band", "method-ref", null, false),
                Arguments.of("absent form + may", null, "may", false),
                Arguments.of("direct + must", "direct", "must", true));
    }

    // ---- walk 1: the scoped reverse walk, seed ring --------------------------------------------

    @ParameterizedTest(name = "seed ring [{0}] kept={3}")
    @MethodSource("sc010Matrix")
    void scopedWalkSeedRing(String label, String form, String band, boolean keptByDefault) {
        GraphSnapshot snapshot = snapshot(List.of(calls(CALLER, SUBJECT, form, band)));

        List<String> defaultWalk = ids(traversal.findImpacted(snapshot, SUBJECT, 1, null,
                CallsFacetPolicy.defaults()).hops());

        assertThat(defaultWalk).as("%s on the default walk", label)
                .containsExactlyElementsOf(keptByDefault ? List.of(CALLER) : List.of());
    }

    @ParameterizedTest(name = "seed ring widened [{0}]")
    @MethodSource("sc010Matrix")
    void everyRowIsPresentWhenBothWidensAreOn(String label, String form, String band,
            boolean keptByDefault) {
        // The anti-vacuity witness for the DROP rows: at IDENTICAL bounds, with both widens on, the hop is
        // present. Without this, "absent" would be satisfiable by a fixture that simply had no such edge.
        GraphSnapshot snapshot = snapshot(List.of(calls(CALLER, SUBJECT, form, band)));

        List<String> widened = ids(traversal.findImpacted(snapshot, SUBJECT, 1, null,
                new CallsFacetPolicy(true, true)).hops());

        assertThat(widened).as("%s under both widens", label).containsExactly(CALLER);
    }

    // ---- walk 1: the scoped reverse walk, BFS ring (depth >= 2) ---------------------------------

    @ParameterizedTest(name = "BFS ring [{0}] kept={3}")
    @MethodSource("sc010Matrix")
    void scopedWalkBfsRing(String label, String form, String band, boolean keptByDefault) {
        // The edge under test sits one hop FURTHER out, so it is crossed by the while-loop's ring rather
        // than the seed ring. Filtering only the seed ring passes every seed-ring case above and fails
        // exactly here.
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:Direct", SUBJECT, "direct", "must"),
                calls(CALLER, "m:Direct", form, band)));

        List<String> defaultWalk = ids(traversal.findImpacted(snapshot, SUBJECT, 3, null,
                CallsFacetPolicy.defaults()).hops());

        assertThat(defaultWalk).as("%s on the BFS ring", label).contains("m:Direct");
        if (keptByDefault) {
            assertThat(defaultWalk).as("%s on the BFS ring", label).contains(CALLER);
        } else {
            assertThat(defaultWalk).as("%s on the BFS ring", label).doesNotContain(CALLER);
        }
        // Anti-vacuity at IDENTICAL bounds.
        assertThat(ids(traversal.findImpacted(snapshot, SUBJECT, 3, null,
                new CallsFacetPolicy(true, true)).hops())).contains(CALLER);
    }

    // ---- walk 2: the polymorphic union, expandsCalls neighbor loop ------------------------------

    @ParameterizedTest(name = "union neighbors [{0}] kept={3}")
    @MethodSource("sc010Matrix")
    void unionNeighborLoop(String label, String form, String band, boolean keptByDefault) {
        GraphSnapshot snapshot = snapshot(List.of(calls(CALLER, SUBJECT, form, band)));

        List<String> members = unionCallers(snapshot, CallsFacetPolicy.defaults());

        assertThat(members).as("%s in the union", label)
                .containsExactlyElementsOf(keptByDefault ? List.of(CALLER) : List.of());
        assertThat(unionCallers(snapshot, new CallsFacetPolicy(true, true)))
                .as("%s widened witness", label).containsExactly(CALLER);
    }

    // ---- walk 2: the union's up-front direct-caller map ------------------------------------------

    @ParameterizedTest(name = "union directCaller map [{0}] kept={3}")
    @MethodSource("sc010Matrix")
    void unionDirectCallerMapIsGatedToo(String label, String form, String band, boolean keptByDefault) {
        // A node that BOTH overrides the subject AND calls it. `directCallerConfidence` is read in
        // assemble() to OVERRIDE the BFS role to CALLER, so a node dropped by the neighbor loop is promoted
        // straight back to a direct caller if the up-front loop is left unfiltered. Gating one loop passes
        // the case above and fails this one.
        GraphSnapshot snapshot = snapshot(List.of(
                calls(CALLER, SUBJECT, form, band),
                CallsFacetFixtures.overrides(CALLER, SUBJECT)));

        PolymorphicCallerUnion.UnionResult impact = new PolymorphicCallerUnion().compute(snapshot, SUBJECT,
                PolymorphicCallerUnion.Mode.IMPACT, 3, GraphTraversalService.DEFAULT_MAX_VISITED_NODES,
                Set.of(), CallsFacetPolicy.defaults());

        PolymorphicCallerUnion.Member member = impact.members().stream()
                .filter(m -> m.artifactId().equals(CALLER)).findFirst().orElseThrow();

        if (keptByDefault) {
            assertThat(member.role()).as("%s: the calls edge survives, so the direct path wins", label)
                    .isEqualTo(PolymorphicCallerUnion.Role.CALLER);
            assertThat(member.via()).isEqualTo("calls");
        } else {
            // FR-012: the node is still a MEMBER — it overrides the subject, and overrides expansion is
            // untouched. What the filter removes is its promotion to CALLER via the dropped `calls` edge.
            assertThat(member.role()).as("%s: the calls edge was dropped, so the node stays a "
                    + "DOWN_OVERRIDE rather than being promoted back to CALLER", label)
                    .isEqualTo(PolymorphicCallerUnion.Role.DOWN_OVERRIDE);
            assertThat(member.via()).isEqualTo("overrides");
        }
    }

    // ---- the named false green, stated directly --------------------------------------------------

    @Test
    @DisplayName("the `\"must\".equals(band)` keep-test would fail three of the six rows")
    void theNamedFalseGreenIsActuallyDistinguishable() {
        // This cell exists so the matrix above cannot be dismissed as belt-and-braces. It computes what
        // the WRONG predicate would have answered and shows it differs on the fail-open rows.
        List<String> divergent = new ArrayList<>();
        for (Arguments row : sc010Matrix()) {
            Object[] cells = row.get();
            String form = (String) cells[1];
            String band = (String) cells[2];
            boolean shipped = CallsFacetPolicy.keep(CallsFacetPolicy.defaults(),
                    calls(CALLER, SUBJECT, form, band));
            // The defect: absence read as "not must" / "not direct".
            boolean naive = "must".equals(band) && "direct".equals(form);
            if (shipped != naive) {
                divergent.add((String) cells[0]);
            }
        }
        assertThat(divergent)
                .as("the three unlabelled/partially-labelled rows are exactly where the naive keep-test "
                        + "silently zeroes blast radius")
                .containsExactly("absent", "form-only", "band-only");
    }

    @Test
    @DisplayName("the two axes are gated independently, not by one `is this labelled` bit")
    void axesAreIndependent() {
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:RefCaller", SUBJECT, "method-ref", "must"),
                calls("m:MayCaller", SUBJECT, "direct", "may")));

        assertThat(ids(traversal.findImpacted(snapshot, SUBJECT, 1, null,
                new CallsFacetPolicy(true, false)).hops()))
                .as("includeMentions alone restores the method-ref hop and NOT the may hop")
                .containsExactly("m:RefCaller");
        assertThat(ids(traversal.findImpacted(snapshot, SUBJECT, 1, null,
                new CallsFacetPolicy(false, true)).hops()))
                .as("includeMay alone restores the may hop and NOT the method-ref hop")
                .containsExactly("m:MayCaller");
    }

    @Test
    @DisplayName("`method-ref` AND `may` on one edge: either widen alone is not enough")
    void bothAxesMustPassForAHopLabelledOnBoth() {
        // No lane produces this combination, which is why the fixture is hand-built. It is the cell that
        // proves the two filters are ANDed rather than ORed.
        GraphSnapshot snapshot = snapshot(List.of(calls(CALLER, SUBJECT, "method-ref", "may")));

        assertThat(ids(walk(snapshot, new CallsFacetPolicy(false, false)))).isEmpty();
        assertThat(ids(walk(snapshot, new CallsFacetPolicy(true, false)))).isEmpty();
        assertThat(ids(walk(snapshot, new CallsFacetPolicy(false, true)))).isEmpty();
        assertThat(ids(walk(snapshot, new CallsFacetPolicy(true, true)))).containsExactly(CALLER);
    }

    private List<ImpactHop> walk(GraphSnapshot snapshot, CallsFacetPolicy policy) {
        return traversal.findImpacted(snapshot, SUBJECT, 1, null, policy).hops();
    }

    private static List<String> unionCallers(GraphSnapshot snapshot, CallsFacetPolicy policy) {
        return new PolymorphicCallerUnion().compute(snapshot, SUBJECT,
                        PolymorphicCallerUnion.Mode.CALLER_ENUMERATION, 3,
                        GraphTraversalService.DEFAULT_MAX_VISITED_NODES, Set.of(), policy)
                .members().stream().map(PolymorphicCallerUnion.Member::artifactId).toList();
    }

    private static List<String> ids(List<ImpactHop> hops) {
        return hops.stream().map(ImpactHop::artifactId).toList();
    }
}
