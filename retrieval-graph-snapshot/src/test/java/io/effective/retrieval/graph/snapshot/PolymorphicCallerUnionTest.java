package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Member;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Mode;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.PathStep;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Role;
import io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.UnionResult;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG2 (Feature 274) — {@link PolymorphicCallerUnion} role-gated bounded BFS: caller enumeration vs impact
 * membership, transitive override closure, UP-super methods-only, multi-implementor union, diamond dedup,
 * exact budget/depth cutoff, per-member confidence (direct-wins / pure-indirect INFERRED), via=overrides
 * marker, link-type scope skip, and graceful degradation. EXACT assertions (full IDs / exact Confidence /
 * exact counts) per TQ-001..005.
 */
class PolymorphicCallerUnionTest {

    private final PolymorphicCallerUnion union = new PolymorphicCallerUnion();
    private static final int BUDGET = GraphTraversalService.DEFAULT_MAX_VISITED_NODES;
    private static final int DEPTH = 8;
    private static final Set<String> UNRESTRICTED = Set.of();

    // ---- T011 (FR-005, FR-008b, US1 AC6): caller node is terminal — no callers-of-callers ------------

    @Test
    void callerEnumerationStopsAtCallerNodeNoCallersOfCallers() {
        // A#x -> B#y -> M ; O#m overrides M ; C#z -> O#m
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:A#x", "m:B#y"),
                calls("m:B#y", "m:M"),
                overrides("m:O#m", "m:M"),
                calls("m:C#z", "m:O#m")));

        UnionResult r = union.compute(snapshot, "m:M", Mode.CALLER_ENUMERATION, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:B#y", "m:C#z");
        assertThat(ids(r)).doesNotContain("m:A#x"); // caller node is terminal (no callers-of-callers)
    }

    // ---- T012 (FR-005, US2 AC5): caller enumeration excludes override METHODS ------------------------

    @Test
    void callerEnumerationExcludesOverrideMethods() {
        // Svc <- AbstractSvc <- Impl (override chain); callers Cs/Ca/Ci
        GraphSnapshot snapshot = snapshot(nestedChain());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:Ca", "m:Ci", "m:Cs");
        assertThat(ids(r)).doesNotContain("m:AbstractSvc#m", "m:Impl#m"); // override methods are waypoints
    }

    // ---- T013 (FR-006, US2 AC4): IMPACT mode transitive closure -------------------------------------

    @Test
    void impactModeTransitiveClosureIncludesOverrideMethodsAndCallers() {
        GraphSnapshot snapshot = snapshot(nestedChain());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.IMPACT, DEPTH, BUDGET, UNRESTRICTED);

        // M's direct caller + override methods + their callers (transitive DOWN closure).
        assertThat(ids(r)).containsExactly("m:AbstractSvc#m", "m:Ca", "m:Ci", "m:Cs", "m:Impl#m");
    }

    // ---- T014 (FR-006, US2 AC2): UP = methods-only, calls-terminal ----------------------------------

    @Test
    void impactUpHierarchyIncludesSuperMethodButExcludesSuperCaller() {
        // Base#m ; Impl#m overrides Base#m ; Cb -> Base#m (caller of the super contract only)
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#m", "m:Base#m"),
                calls("m:Cb", "m:Base#m")));

        UnionResult r = union.compute(snapshot, "m:Impl#m", Mode.IMPACT, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(ids(r)).contains("m:Base#m"); // up-hierarchy super METHOD present
        assertThat(ids(r)).doesNotContain("m:Cb"); // super-method CALLER absent (UP = methods only)
        assertThat(ids(r)).containsExactly("m:Base#m");
    }

    // ---- T015 (FR-005/FR-006, US3 AC1, US2 AC1): multi-implementor union -----------------------------

    @Test
    void multiImplementorCallerEnumerationUnionsAllImplementorCallers() {
        GraphSnapshot snapshot = snapshot(multiImpl());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:Ca", "m:Cb", "m:Ci");
    }

    @Test
    void multiImplementorImpactIncludesBothOverrideMethodsAndCallers() {
        GraphSnapshot snapshot = snapshot(multiImpl());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.IMPACT, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:Ca", "m:Cb", "m:Ci", "m:ImplA#m", "m:ImplB#m");
    }

    // ---- T016 (FR-009, US4 AC3): diamond dedup + termination -----------------------------------------

    @Test
    @Timeout(5)
    void diamondHierarchyDedupesCallerOnceAndTerminates() {
        // Diamond: D#m overrides BOTH B1#m and B2#m (reachable two ways from a shared super); caller Cd.
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:B1#m", "m:Top#m"),
                overrides("m:B2#m", "m:Top#m"),
                overrides("m:D#m", "m:B1#m"),
                overrides("m:D#m", "m:B2#m"),
                calls("m:Cd", "m:D#m")));

        UnionResult r = union.compute(snapshot, "m:Top#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        // Cd reachable via two overrides paths (Top<-B1<-D and Top<-B2<-D) appears EXACTLY once.
        assertThat(ids(r)).containsExactly("m:Cd");
    }

    // ---- T017 (FR-008/FR-008a/FR-008b, US4 AC4): exact budget cutoff --------------------------------

    @Test
    void budgetCutoffVisitsExactlyBudgetNodesAndTruncatesHonestly() {
        // M with 5 direct callers; budget=3 admits M + 2 callers (ascending ID), then truncates.
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:C1", "m:M"),
                calls("m:C2", "m:M"),
                calls("m:C3", "m:M"),
                calls("m:C4", "m:M"),
                calls("m:C5", "m:M")));

        UnionResult r = union.compute(snapshot, "m:M", Mode.CALLER_ENUMERATION, DEPTH, 3, UNRESTRICTED);

        assertThat(r.nodesVisited()).isEqualTo(3); // M counts as the first visited node (FR-008a)
        assertThat(r.budgetExhausted()).isTrue();
        // Ascending-artifactId BFS admits C1, C2 (the first two of the five) before the cutoff.
        assertThat(ids(r)).containsExactly("m:C1", "m:C2");
    }

    @Test
    void budgetExactlyAtCeilingIsAdmittedNoTruncation() {
        // 2 callers, budget=3 = M + 2 callers exactly: admitted, not truncated (boundary case).
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:C1", "m:M"),
                calls("m:C2", "m:M")));

        UnionResult r = union.compute(snapshot, "m:M", Mode.CALLER_ENUMERATION, DEPTH, 3, UNRESTRICTED);

        assertThat(r.nodesVisited()).isEqualTo(3);
        assertThat(r.budgetExhausted()).isFalse();
        assertThat(ids(r)).containsExactly("m:C1", "m:C2");
    }

    // ---- T018 (D6a, FR-008): per-request maxDepth honored -------------------------------------------

    @Test
    void perRequestMaxDepthGovernsCutoff() {
        // Svc <- Impl (override) ; Ci -> Svc#m (depth1 caller) ; Cd -> Impl#m (depth2: M->overrides->Impl->calls->Cd)
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#m", "m:Svc#m"),
                calls("m:Ci", "m:Svc#m"),
                calls("m:Cd", "m:Impl#m")));

        UnionResult shallow = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, 1, BUDGET,
                UNRESTRICTED);
        UnionResult deep = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, 8, BUDGET,
                UNRESTRICTED);

        // depth 1: only the direct caller of Svc#m (Cd is at depth 2 via the overrides->calls path).
        assertThat(ids(shallow)).containsExactly("m:Ci");
        // depth 8: the override-reached caller is admitted too.
        assertThat(ids(deep)).containsExactly("m:Cd", "m:Ci");
    }

    // ---- T019 (FR-011, D8): link-type scope skip ----------------------------------------------------

    @Test
    void callsScopedQuerySkipsOverridesExpansion() {
        GraphSnapshot snapshot = snapshot(multiImpl());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                Set.of("calls")); // non-empty, lacks "overrides"

        // Only the direct caller of Svc#m; no override-reached callers (zero overrides expansion).
        assertThat(ids(r)).containsExactly("m:Ci");
    }

    // ---- T019a (US3 AC3, FR-007): CALLER_ENUMERATION (DOWN) excludes UP super methods ----------------

    @Test
    void callerEnumerationExcludesUpSuperMethods() {
        // M (=Impl#m) overrides Base#m ; caller Ci -> M ; Cb -> Base#m
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#m", "m:Base#m"),
                calls("m:Ci", "m:Impl#m"),
                calls("m:Cb", "m:Base#m")));

        UnionResult r = union.compute(snapshot, "m:Impl#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:Ci"); // DOWN-only: no up-hierarchy expansion at all
        assertThat(ids(r)).doesNotContain("m:Base#m", "m:Cb");
    }

    // ---- T019b (US1 AC4, FR-010): per-member confidence ---------------------------------------------

    @Test
    void pureIndirectCallerIsInferredDirectCallerKeepsExtractedConfidence() {
        // Ci is a DIRECT (HEURISTIC) caller of Svc#m ; Ca reaches via ImplA#m overrides Svc#m (indirect).
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:ImplA#m", "m:Svc#m"),
                calls("m:Ci", "m:Svc#m", Confidence.HEURISTIC),
                calls("m:Ca", "m:ImplA#m", Confidence.EXACT)));

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(confidence(r, "m:Ci")).isEqualTo(Confidence.HEURISTIC); // direct keeps extracted
        assertThat(confidence(r, "m:Ca")).isEqualTo(Confidence.INFERRED); // pure-indirect = INFERRED
    }

    // ---- CG3 (275, T016/D5, Story 1 AC4): direct bytecode-confirmed EXACT band flows through the union ----

    @Test
    void directBytecodeConfirmedCallerCarriesExactPureIndirectStaysInferred() {
        // CG3 (275): Cd is a DIRECT caller of Svc#m whose calls edge is the bytecode-confirmed EXACT band;
        // Ca reaches Svc#m only via ImplA#m overrides Svc#m (pure-indirect). The union composes with the band
        // WITHOUT a new rule: the direct path is authoritative, so Cd surfaces as EXACT (the band flows
        // through), while the override-reached Ca stays INFERRED (FR-009 / I5).
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:ImplA#m", "m:Svc#m"),
                calls("m:Cd", "m:Svc#m", Confidence.EXACT),       // direct, bytecode-confirmed band
                calls("m:Ca", "m:ImplA#m", Confidence.HEURISTIC))); // reaches Svc#m only via overrides

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(confidence(r, "m:Cd")).isEqualTo(Confidence.EXACT);    // direct band flows through
        assertThat(confidence(r, "m:Ca")).isEqualTo(Confidence.INFERRED); // pure-indirect = INFERRED
    }

    // ---- T019c (US1 AC5, FR-010): dual-path direct wins ----------------------------------------------

    @Test
    void dualPathCallerAppearsOnceWithDirectConfidence() {
        // Cd both DIRECTLY calls Svc#m (HEURISTIC) AND calls Impl#m which overrides Svc#m (indirect path).
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#m", "m:Svc#m"),
                calls("m:Cd", "m:Svc#m", Confidence.HEURISTIC),
                calls("m:Cd", "m:Impl#m", Confidence.EXACT)));

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:Cd"); // exactly once (deduped)
        assertThat(confidence(r, "m:Cd")).isEqualTo(Confidence.HEURISTIC); // direct wins (not INFERRED)
    }

    // ---- T019f (FR-005/FR-010): node that BOTH overrides M AND directly calls M -----------------------

    @Test
    void nodeThatOverridesMAndDirectlyCallsMSurfacesAsDirectCaller() {
        // The super.m() / interface-typed self-delegation shape: Impl#m overrides Svc#m AND directly calls
        // Svc#m. The direct call path is authoritative — Impl#m MUST surface as a direct CALLER (calls
        // provenance, stored HEURISTIC confidence), NOT be swallowed by its DOWN_OVERRIDE waypoint role.
        // Cx is an additional ordinary caller of the override Impl#m (proves the waypoint expansion still
        // fires — the dual-role node is still a DOWN_OVERRIDE waypoint that its own callers reach through).
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:Impl#m", "m:Svc#m"),
                calls("m:Impl#m", "m:Svc#m", Confidence.HEURISTIC),
                calls("m:Cx", "m:Impl#m", Confidence.EXACT)));

        UnionResult enumeration = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        // CALLER_ENUMERATION: Impl#m is a direct caller (calls Svc#m) AND Cx is a caller of the override.
        assertThat(ids(enumeration)).containsExactly("m:Cx", "m:Impl#m");
        // Impl#m's confidence is its DIRECT (authoritative) confidence, NOT the via-overrides INFERRED
        // downgrade — the direct call path wins (FR-010).
        assertThat(confidence(enumeration, "m:Impl#m")).isEqualTo(Confidence.HEURISTIC);
        assertThat(via(enumeration, "m:Impl#m")).isEqualTo("calls"); // direct path wins over overrides
        assertThat(role(enumeration, "m:Impl#m")).isEqualTo(Role.CALLER);
        // Cx (caller of the override) is reached through the overrides waypoint → INFERRED + overrides.
        assertThat(confidence(enumeration, "m:Cx")).isEqualTo(Confidence.INFERRED);
        assertThat(via(enumeration, "m:Cx")).isEqualTo("overrides");
        // The direct-caller path for Impl#m is a single calls hop straight from M.
        List<PathStep> implPath = enumeration.callerPaths().get("m:Impl#m");
        assertThat(implPath).extracting(PathStep::artifactId).containsExactly("m:Svc#m", "m:Impl#m");
        assertThat(implPath).extracting(PathStep::linkType).containsExactly(null, "calls");

        // IMPACT: Impl#m is still a member (unchanged/improved — it was already a DOWN_OVERRIDE member); the
        // override-method waypoint behavior is preserved so Cx is still reached through it.
        UnionResult impact = union.compute(snapshot, "m:Svc#m", Mode.IMPACT, DEPTH, BUDGET, UNRESTRICTED);
        assertThat(ids(impact)).containsExactly("m:Cx", "m:Impl#m");
    }

    // ---- T019d (US3 AC2, FR-010): multi-implementor confidence split ---------------------------------

    @Test
    void multiImplementorConfidenceSplit() {
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:ImplA#m", "m:Svc#m"),
                overrides("m:ImplB#m", "m:Svc#m"),
                calls("m:Ca", "m:ImplA#m", Confidence.EXACT),
                calls("m:Cb", "m:ImplB#m", Confidence.EXACT),
                calls("m:Ci", "m:Svc#m", Confidence.HEURISTIC)));

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(confidence(r, "m:Ca")).isEqualTo(Confidence.INFERRED);
        assertThat(confidence(r, "m:Cb")).isEqualTo(Confidence.INFERRED);
        assertThat(confidence(r, "m:Ci")).isEqualTo(Confidence.HEURISTIC);
    }

    // ---- via marker + path (D6, data-model TraversePath policy) --------------------------------------

    @Test
    void viaMarkerAndPathReflectReachMechanism() {
        // Ci direct caller of Svc#m ; Ca reaches via ImplA#m overrides Svc#m.
        GraphSnapshot snapshot = snapshot(List.of(
                overrides("m:ImplA#m", "m:Svc#m"),
                calls("m:Ci", "m:Svc#m"),
                calls("m:Ca", "m:ImplA#m")));

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.CALLER_ENUMERATION, DEPTH, BUDGET,
                UNRESTRICTED);

        assertThat(via(r, "m:Ci")).isEqualTo("calls");      // direct caller
        assertThat(via(r, "m:Ca")).isEqualTo("overrides");  // reached through an overrides hop

        // The Ca path passes through the ImplA#m overrides waypoint then the calls hop to Ca.
        List<PathStep> caPath = r.callerPaths().get("m:Ca");
        assertThat(caPath).extracting(PathStep::artifactId)
                .containsExactly("m:Svc#m", "m:ImplA#m", "m:Ca");
        assertThat(caPath).extracting(PathStep::linkType)
                .containsExactly(null, "overrides", "calls");

        // The direct caller path is a single calls hop.
        List<PathStep> ciPath = r.callerPaths().get("m:Ci");
        assertThat(ciPath).extracting(PathStep::artifactId).containsExactly("m:Svc#m", "m:Ci");
        assertThat(ciPath).extracting(PathStep::linkType).containsExactly(null, "calls");
    }

    @Test
    void impactOverrideReachedCallerCarriesOverridesViaAndInferred() {
        // Ca (caller of ImplA#m) surfaces as via=overrides + INFERRED on the impact surface (RC-006).
        GraphSnapshot snapshot = snapshot(multiImpl());

        UnionResult r = union.compute(snapshot, "m:Svc#m", Mode.IMPACT, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(via(r, "m:Ca")).isEqualTo("overrides");
        assertThat(confidence(r, "m:Ca")).isEqualTo(Confidence.INFERRED);
        assertThat(via(r, "m:Ci")).isEqualTo("calls");
        // The override METHOD inherits its stored overrides-edge confidence (EXACT source-derived per CG1).
        assertThat(role(r, "m:ImplA#m")).isEqualTo(Role.DOWN_OVERRIDE);
        assertThat(confidence(r, "m:ImplA#m")).isEqualTo(Confidence.EXACT);
        assertThat(via(r, "m:ImplA#m")).isEqualTo("overrides");
    }

    // ---- T019e (RC-004): graceful degradation — no overrides edges ----------------------------------

    @Test
    void noOverridesEdgesDegradesToDirectCallers() {
        // A snapshot with only `calls` edges (pre-CG1 / un-reindexed): direct callers only, no error.
        GraphSnapshot snapshot = snapshot(List.of(
                calls("m:C1", "m:M"),
                calls("m:C2", "m:M")));

        UnionResult r = union.compute(snapshot, "m:M", Mode.CALLER_ENUMERATION, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(ids(r)).containsExactly("m:C1", "m:C2");
        assertThat(r.budgetExhausted()).isFalse();
        assertThat(via(r, "m:C1")).isEqualTo("calls");
    }

    @Test
    void interfaceMethodWithNoCallersOrOverridesYieldsEmptyUnion() {
        GraphSnapshot snapshot = snapshot(List.of(calls("m:Other", "m:Unrelated")));

        UnionResult r = union.compute(snapshot, "m:M", Mode.CALLER_ENUMERATION, DEPTH, BUDGET, UNRESTRICTED);

        assertThat(r.members()).isEmpty();
        assertThat(r.budgetExhausted()).isFalse();
        assertThat(r.nodesVisited()).isEqualTo(1); // M itself
    }

    // ---- fixtures ------------------------------------------------------------------------------------

    /** Svc <- AbstractSvc <- Impl, with callers Cs (of Svc#m), Ca (of AbstractSvc#m), Ci (of Impl#m). */
    private List<Link> nestedChain() {
        return List.of(
                overrides("m:AbstractSvc#m", "m:Svc#m"),
                overrides("m:Impl#m", "m:AbstractSvc#m"),
                calls("m:Cs", "m:Svc#m"),
                calls("m:Ca", "m:AbstractSvc#m"),
                calls("m:Ci", "m:Impl#m"));
    }

    /** Svc with ImplA#m / ImplB#m overriding; callers Ca (of ImplA), Cb (of ImplB), Ci (direct of Svc#m). */
    private List<Link> multiImpl() {
        return List.of(
                overrides("m:ImplA#m", "m:Svc#m"),
                overrides("m:ImplB#m", "m:Svc#m"),
                calls("m:Ca", "m:ImplA#m", Confidence.EXACT),
                calls("m:Cb", "m:ImplB#m", Confidence.EXACT),
                calls("m:Ci", "m:Svc#m", Confidence.HEURISTIC));
    }

    private List<String> ids(UnionResult r) {
        return r.members().stream().map(Member::artifactId).toList();
    }

    private Confidence confidence(UnionResult r, String id) {
        return r.members().stream().filter(m -> m.artifactId().equals(id)).map(Member::confidence)
                .findFirst().orElseThrow(() -> new AssertionError("no member " + id));
    }

    private String via(UnionResult r, String id) {
        return r.members().stream().filter(m -> m.artifactId().equals(id)).map(Member::via)
                .findFirst().orElseThrow(() -> new AssertionError("no member " + id));
    }

    private Role role(UnionResult r, String id) {
        return r.members().stream().filter(m -> m.artifactId().equals(id)).map(Member::role)
                .findFirst().orElseThrow(() -> new AssertionError("no member " + id));
    }

    private GraphSnapshot snapshot(List<Link> links) {
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream().map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    private Link calls(String source, String target) {
        return calls(source, target, Confidence.HEURISTIC);
    }

    private Link calls(String source, String target, Confidence confidence) {
        return link(source, target, "calls", confidence);
    }

    private Link overrides(String source, String target) {
        return link(source, target, "overrides", Confidence.EXACT);
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "graph-test", "generation-1", List.of(evidence));
    }

    @Test
    void explicitScopeWithoutCallsCannotPromoteDirectOrIndirectCallers() {
        GraphSnapshot graph = snapshot(List.of(
                overrides("m:Impl#m", "m:Svc#m"),
                calls("m:Indirect", "m:Impl#m"),
                calls("m:Direct", "m:Svc#m")));

        UnionResult overridesOnly = union.compute(graph, "m:Svc#m", Mode.IMPACT, 2, 2, Set.of("overrides"));
        UnionResult unknown = union.compute(graph, "m:Svc#m", Mode.CALLER_ENUMERATION, 2, 1, Set.of("unknown_type"));

        assertThat(overridesOnly.members()).extracting(Member::artifactId, Member::role)
                .containsExactly(org.assertj.core.api.Assertions.tuple("m:Impl#m", Role.DOWN_OVERRIDE));
        assertThat(overridesOnly.nodesVisited()).isEqualTo(2);
        assertThat(overridesOnly.budgetExhausted()).isFalse();
        assertThat(overridesOnly.callerPaths()).isEmpty();
        assertThat(unknown.members()).isEmpty();
        assertThat(unknown.nodesVisited()).isEqualTo(1);
        assertThat(unknown.budgetExhausted()).isFalse();
    }
}
