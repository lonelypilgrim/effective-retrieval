package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.link;
import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T008, FR-003/FR-004, US2 scenarios 1-6): {@code depthFrontier} names the nodes at depth
 * {@code maxDepth} whose next step would add a row, decided by each walk's own neighbor rule. Every case also
 * checks that the detector changes nothing else: the rows, the cycle flag, the budget figures and the leaf rows are
 * equal to a walk with the detector off. All ids are synthetic {@code com.acme}.
 */
class GraphTraversalServiceDepthFrontierTest {

    private static final String A = "java.class:com.acme.A";
    private static final String B = "java.class:com.acme.B";
    private static final String C = "java.class:com.acme.C";
    private static final String D = "java.class:com.acme.D";
    private static final int BUDGET = 10_000;

    private final GraphTraversalService on = new GraphTraversalService();
    private final GraphTraversalService off = new GraphTraversalService(false);

    @Test
    void aChainFiresUntilTheWalkReachesItsEnd() {
        GraphSnapshot chain = snapshot(link(B, A, "uses"), link(C, B, "uses"), link(D, C, "uses"));

        assertThat(frontier(chain, A, 1)).containsExactly(B);
        assertThat(frontier(chain, A, 2)).containsExactly(C);
        assertThat(frontier(chain, A, 3)).isEmpty();
        assertThat(frontier(chain, A, 8)).isEmpty();
    }

    @Test
    void atDepthZeroTheOriginItselfIsTheFrontier() {
        GraphSnapshot chain = snapshot(link(B, A, "uses"));

        assertThat(frontier(chain, A, 0)).containsExactly(A);
    }

    @Test
    void aLinkOutsideTheScopeDoesNotFireUntilTheScopeAdmitsIt() {
        GraphSnapshot graph = snapshot(link(B, A, "calls"), link(C, B, "uses"));

        assertThat(walk(graph, A, 1, Set.of("calls"), false, null, false).depthFrontier()).isEmpty();
        assertThat(walk(graph, A, 1, Set.of("calls", "uses"), false, null, false).depthFrontier())
                .containsExactly(B);
    }

    @Test
    void anImportOnlyLinkFiresOnlyWhenWidened() {
        GraphSnapshot graph = snapshot(link(B, A, "uses"),
                link(C, B, "references_type", Map.of("defaultWalk", "exclude")));

        assertThat(walk(graph, A, 1, Set.of(), false, null, false).depthFrontier()).isEmpty();
        assertThat(walk(graph, A, 1, Set.of(), false, null, true).depthFrontier()).containsExactly(B);
    }

    @Test
    void aLexicalLinkFiresOnlyWhenWidened() {
        GraphSnapshot graph = snapshot(link(B, A, "uses"), link(C, B, "lexical.mentions"));

        assertThat(walk(graph, A, 1, Set.of(), false, null, false).depthFrontier()).isEmpty();
        assertThat(walk(graph, A, 1, Set.of(), true, null, false).depthFrontier()).containsExactly(B);
    }

    @Test
    void aMayCallFiresOnlyWhenWidened() {
        GraphSnapshot graph = snapshot(link(B, A, "uses"),
                link(C, B, "calls", Map.of("targetResolution", "may")));

        assertThat(walk(graph, A, 1, Set.of(), false, CallsFacetPolicy.defaults(), false).depthFrontier())
                .isEmpty();
        assertThat(walk(graph, A, 1, Set.of(), false, new CallsFacetPolicy(false, true), false).depthFrontier())
                .containsExactly(B);
    }

    @Test
    void aNeighborThatIsAlreadyARowOrTheOriginDoesNotFire() {
        // B and C both depend on A; C also depends on B, and A depends on B (a cycle through the origin).
        GraphSnapshot graph = snapshot(link(B, A, "uses"), link(C, A, "uses"), link(C, B, "uses"),
                link(A, B, "uses"));

        ImpactTraversalResult result = walk(graph, A, 1, Set.of(), false, null, false);

        assertThat(result.hops()).extracting(h -> h.artifactId()).containsExactly(B, C);
        assertThat(result.depthFrontier()).isEmpty();
    }

    @Test
    void anUntakenLeafLinkFires() {
        GraphSnapshot graph = snapshot(link(B, A, "uses"), leaf(C, B));

        assertThat(frontier(graph, A, 1)).containsExactly(B);
        assertThat(rowIds(graph, A, 2)).contains(C);
    }

    @Test
    void aLeafRowNeverExpandsSoItIsNeverAFrontierNode() {
        // B is a leaf row at depth 1; C depends on B, but no depth reaches C through a leaf row.
        GraphSnapshot graph = snapshot(leaf(B, A), link(C, B, "uses"));

        assertThat(frontier(graph, A, 1)).isEmpty();
        assertThat(rowIds(graph, A, 2)).containsExactly(B);
    }

    @Test
    void anUpSuperBeyondTheLastLevelFires() {
        String impl = "java.method:com.acme.InventoryDaoImpl#load()";
        String api = "java.method:com.acme.InventoryDao#load()";
        String root = "java.method:com.acme.Dao#load()";
        GraphSnapshot graph = snapshot(link(impl, api, "overrides"), link(api, root, "overrides"));

        assertThat(rowIds(graph, impl, 1)).containsExactly(api);
        assertThat(frontier(graph, impl, 1)).containsExactly(api);
        assertThat(rowIds(graph, impl, 2)).containsExactlyInAnyOrder(api, root);
        assertThat(frontier(graph, impl, 2)).isEmpty();
    }

    @Test
    void aDownOverridersCallerBeyondTheLastLevelFires() {
        String api = "java.method:com.acme.InventoryDao#load()";
        String impl = "java.method:com.acme.InventoryDaoImpl#load()";
        String caller = "java.method:com.acme.InventoryService#reserve()";
        GraphSnapshot graph = snapshot(link(impl, api, "overrides"), link(caller, impl, "calls"));

        assertThat(frontier(graph, api, 1)).containsExactly(impl);
        assertThat(rowIds(graph, api, 2)).contains(caller);
    }

    @Test
    void inARollUpANeighborAnotherElementReachedDoesNotFire() {
        String type = "java.class:com.acme.Inventory";
        String m1 = "java.method:com.acme.Inventory#a()";
        String m2 = "java.method:com.acme.Inventory#b()";
        String x = "java.method:com.acme.X#x()";
        String y = "java.method:com.acme.Y#y()";
        // x calls m1, y calls m2 and y calls x: y is a row through m2 at depth 1.
        GraphSnapshot graph = snapshot(link(type, m1, "declares"), link(type, m2, "declares"),
                link(x, m1, "calls"), link(y, m2, "calls"), link(y, x, "calls"));

        ImpactTraversalResult result = rolledUp(graph, type, List.of(m1, m2), 1);

        assertThat(result.hops()).extracting(h -> h.artifactId()).containsExactlyInAnyOrder(x, y);
        assertThat(result.depthFrontier()).isEmpty();
    }

    @Test
    void inARollUpOneElementsRealFrontierFiresOnce() {
        String type = "java.class:com.acme.Inventory";
        String m1 = "java.method:com.acme.Inventory#a()";
        String m2 = "java.method:com.acme.Inventory#b()";
        String x = "java.method:com.acme.X#x()";
        String z = "java.method:com.acme.Z#z()";
        GraphSnapshot graph = snapshot(link(type, m1, "declares"), link(type, m2, "declares"),
                link(x, m1, "calls"), link(x, m2, "calls"), link(z, x, "calls"));

        ImpactTraversalResult result = rolledUp(graph, type, List.of(m1, m2), 1);

        assertThat(result.depthFrontier()).containsExactly(x);
        assertThat(rolledUp(graph, type, List.of(m1, m2), 2).hops()).extracting(h -> h.artifactId())
                .contains(z);
    }

    @Test
    void theDetectorConsumesNoBudget() {
        GraphSnapshot graph = snapshot(link(B, A, "uses"), link(C, B, "uses"), link(D, C, "uses"),
                link(D, B, "uses"));
        for (int budget = 1; budget <= 5; budget++) {
            for (int depth = 0; depth <= 3; depth++) {
                ImpactTraversalResult withDetector = on.findImpactedPolymorphic(graph, A, depth, budget, Set.of(),
                        false, null, false);
                ImpactTraversalResult without = off.findImpactedPolymorphic(graph, A, depth, budget, Set.of(),
                        false, null, false);
                assertSameWalk(withDetector, without);
                // The detector-off control shares the walk's call sites, so a budget spent at a call site would
                // move both sides alike. Pin the figure absolutely too: the budget holds the origin and the rows.
                if (!withDetector.budgetExhausted()) {
                    assertThat(withDetector.nodesVisited()).as("budget %d, depth %d", budget, depth)
                            .isEqualTo(withDetector.hops().size() + 1);
                }
            }
        }
        // A budget of exactly the origin plus the one row is not exhausted, though the frontier holds C and D.
        ImpactTraversalResult tight = on.findImpactedPolymorphic(graph, A, 1, 2, Set.of(), false, null, false);
        assertThat(tight.hops()).extracting(h -> h.artifactId()).containsExactly(B);
        assertThat(tight.depthFrontier()).containsExactly(B);
        assertThat(tight.budgetExhausted()).isFalse();
        assertThat(tight.nodesVisited()).isEqualTo(2);
    }

    private Set<String> frontier(GraphSnapshot graph, String origin, int maxDepth) {
        return walk(graph, origin, maxDepth, Set.of(), false, null, false).depthFrontier();
    }

    private Set<String> rowIds(GraphSnapshot graph, String origin, int maxDepth) {
        return walk(graph, origin, maxDepth, Set.of(), false, null, false).hops().stream()
                .map(h -> h.artifactId()).collect(java.util.stream.Collectors.toSet());
    }

    private ImpactTraversalResult walk(GraphSnapshot graph, String origin, int maxDepth, Set<String> scope,
            boolean includeLexical, CallsFacetPolicy policy, boolean includeImportOnly) {
        ImpactTraversalResult result = on.findImpactedPolymorphic(graph, origin, maxDepth, BUDGET, scope,
                includeLexical, policy, includeImportOnly);
        ImpactTraversalResult control = off.findImpactedPolymorphic(graph, origin, maxDepth, BUDGET, scope,
                includeLexical, policy, includeImportOnly);
        assertSameWalk(result, control);
        return result;
    }

    private ImpactTraversalResult rolledUp(GraphSnapshot graph, String origin, List<String> members, int maxDepth) {
        ImpactTraversalResult result = on.findImpactedRolledUp(graph, origin, members, maxDepth, BUDGET, Set.of(),
                false, null, false);
        assertSameWalk(result, off.findImpactedRolledUp(graph, origin, members, maxDepth, BUDGET, Set.of(), false,
                null, false));
        return result;
    }

    /** The detector is read-only: everything but {@code depthFrontier} equals the walk without it. */
    static void assertSameWalk(ImpactTraversalResult withDetector, ImpactTraversalResult without) {
        assertThat(withDetector.hops()).isEqualTo(without.hops());
        assertThat(withDetector.cycleDetected()).isEqualTo(without.cycleDetected());
        assertThat(withDetector.budgetExhausted()).isEqualTo(without.budgetExhausted());
        assertThat(withDetector.nodesVisited()).isEqualTo(without.nodesVisited());
        assertThat(withDetector.leafRows()).isEqualTo(without.leafRows());
        assertThat(without.depthFrontier()).isEmpty();
    }

    private static Link leaf(String source, String target) {
        return link(source, target, "references_type", Map.of("defaultWalk", "leaf", "sites", List.of("field"),
                "members", List.of(source + "#m")));
    }
}
