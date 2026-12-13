package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.reaches;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a / FR-016) — <strong>{@code BUDGET_PARTIAL}, the one verdict of six that had no
 * test at all.</strong>
 *
 * <p>It is also the one whose absence would be least visible and most damaging. Every other verdict
 * announces itself; a budget that silently degraded into {@code NOT_IN_GRAPH} would hand a caller a
 * negative — with a posture, and a reason that reads like a closed enumeration — for a search that
 * never finished. On an open posture that negative is merely uninformative. On a closed one it would
 * be a false statement about the program, produced by a search that gave up.
 *
 * <p>So the property is: <em>a bounded search that stopped early is UNKNOWN, never a negative.</em>
 * It is asserted against a graph genuinely larger than
 * {@link FactClaim#REACHES_NODE_BUDGET}, because a mocked budget would test the mock. The fixture is
 * built once for the class and kept deliberately thin — one evidence record, no fields — since the
 * only thing under test is the traversal count.
 */
class ReachesNodeBudgetTest {

    /** Star graph: hub → N leaves, plus an unreachable target the search will never find. */
    private static GraphSnapshot oversizedGraph;

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    @BeforeAll
    static void buildOversizedGraph() {
        int leaves = FactClaim.REACHES_NODE_BUDGET + 2;
        List<Artifact> artifacts = new ArrayList<>(leaves + 2);
        List<Link> links = new ArrayList<>(leaves);
        artifacts.add(node("hub"));
        artifacts.add(node("island")); // reachable from nothing — the search must exhaust looking
        for (int i = 0; i < leaves; i++) {
            artifacts.add(node("leaf" + i));
            links.add(edge("java.class:hub", "java.class:leaf" + i));
        }
        oversizedGraph = new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    @Test
    void aSearchThatExhaustsTheNodeBudgetIsUnknownRatherThanNegative() {
        ClaimResult r = evaluator.evaluate(oversizedGraph, registry(), null,
                reaches("hub", "island", 3, List.of()));

        assertThat(r.verdict())
                .describedAs("FR-016: the search stopped before closure, so 'not found' is a fact about "
                        + "the search, not about the program")
                .isEqualTo(ClaimVerdict.BUDGET_PARTIAL);
        // Feature 496 (FR-001): a search that stopped early has no path to show.
        assertThat(r.witnessPath()).isNull();
        assertThat(r.posture())
                .describedAs("posture answers 'does absence mean anything?' — there is no enumerated "
                        + "absence here, only an unfinished search, and attaching a posture would "
                        + "invite exactly the reading FR-016 exists to prevent")
                .isNull();
        assertThat(r.reason())
                .contains(String.valueOf(FactClaim.REACHES_NODE_BUDGET))
                .contains("UNKNOWN, not negative");
    }

    @Test
    void theBudgetVerdictIsNotDecisiveSoARollupNeverCountsItAsAnAnswer() {
        assertThat(ClaimVerdict.BUDGET_PARTIAL.isDecisive())
                .describedAs("a caller measuring how many claims were settled must not be told this one "
                        + "was")
                .isFalse();
        assertThat(ClaimVerdict.BUDGET_PARTIAL.requiresPosture()).isFalse();
    }

    @Test
    void aTargetFoundBeforeTheBudgetIsStillConfirmedInTheSameOversizedGraph() {
        // The control that makes the budget test mean something: the traversal is not simply broken on
        // a large graph. The same 50,002-node fixture confirms a real one-hop path.
        ClaimResult r = evaluator.evaluate(oversizedGraph, registry(), null,
                reaches("hub", "leaf0", 3, List.of()));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.reason()).contains("reached at depth 1");
    }

    @Test
    void aBoundedSearchInsideTheBudgetStillReportsAnHonestAbsence() {
        // And the other control: BUDGET_PARTIAL must not become the answer to every miss. A small
        // graph that genuinely closes reports NOT_IN_GRAPH with its posture, as before.
        GraphSnapshot small = new GraphSnapshotStore().build("g", "g",
                List.of(node("a"), node("b")), List.of());
        ClaimResult r = evaluator.evaluate(small, registry(), null,
                reaches("a", "b", 3, List.of()));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture())
                .describedAs("a path crosses many relations, so the weakest link governs: a reaches "
                        + "negative is never a closed-world claim, whatever the filter declared")
                .isEqualTo(io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.OPEN);
    }

    // ===== fixtures =====

    private static Artifact node(String name) {
        String id = "java.class:" + name;
        return new Artifact(id, "java.class", "m", name, name, name, name, "src/x.java:1", Map.of(),
                "test", "g", List.of(new Evidence("test", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link edge(String from, String to) {
        return new Link(from + ":calls:" + to, from, to, "calls", Confidence.EXACT, "calls", Map.of(),
                "test", "g", List.of(new Evidence("test", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }
}
