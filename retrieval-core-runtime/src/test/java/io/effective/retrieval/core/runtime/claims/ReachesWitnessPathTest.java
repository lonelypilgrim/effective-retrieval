package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T008; FR-001, FR-002, FR-003, TQ-001): a confirmed {@code reaches} carries the hop-by-hop path the
 * walk found, every path is re-checked by the independent {@link WitnessPathValidator}, and every pre-existing field
 * of the result is pinned to its pre-feature literal value.
 */
class ReachesWitnessPathTest {

    private static final ClaimEvidence LINK_EV = ClaimEvidence.source("test", "api/link.java", 42, 42);

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private static Artifact m(String name) {
        return artifact("java.method:" + name, "java.method", name, "app." + name.toUpperCase() + "#" + name + "()");
    }

    private static String id(String name) {
        return "java.method:" + name;
    }

    private static WitnessHop hop(String from, String to, String type) {
        return new WitnessHop(id(from), id(to), type, LINK_EV);
    }

    private ClaimResult check(GraphSnapshot g, String from, String to, Integer maxHops, List<String> types) {
        return evaluator.evaluate(g, registry(), null, reaches(from, to, maxHops, types));
    }

    @Test
    void depthOneIsTheSingleLink() {
        GraphSnapshot g = graph(List.of(m("a"), m("b")), List.of(link(id("a"), id("b"), "calls")));
        ClaimResult r = check(g, "a", "b", null, null);
        assertThat(WitnessPathValidator.validate(g, r, Set.of(id("a")))).containsExactly(hop("a", "b", "calls"));
    }

    @Test
    void aMixedTypePathListsEveryHopInOrderAndKeepsThePreFeatureFields() {
        GraphSnapshot g = graph(List.of(m("a"), m("b"), m("c"), m("t")), List.of(
                link(id("a"), id("b"), "calls"), link(id("b"), id("c"), "calls"), link(id("c"), id("t"), "writes")));
        ClaimResult r = check(g, "a", "t", null, null);
        assertThat(WitnessPathValidator.validate(g, r, Set.of(id("a")))).containsExactly(
                hop("a", "b", "calls"), hop("b", "c", "calls"), hop("c", "t", "writes"));
        // FR-003: the pre-feature fields, byte for byte.
        assertThat(r.witnesses()).containsExactly(id("t"));
        assertThat(r.evidence()).containsExactly(LINK_EV);
        assertThat(r.reason()).isEqualTo("reached at depth 3 via writes");
        assertThat(r.subject()).isEqualTo(ClaimReference.of("a").resolvedAs(ClaimReference.Resolution.INFERRED, 1, id("a")));
        assertThat(r.object()).isEqualTo(ClaimReference.of("t").resolvedAs(ClaimReference.Resolution.INFERRED, 1, id("t")));
        assertThat(r.posture()).isNull();
        assertThat(r.candidates()).isEmpty();
    }

    @Test
    void aTenHopChainAtTheCeilingListsTenHops() {
        List<Artifact> nodes = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            nodes.add(m("n" + i));
            if (i > 0) {
                links.add(link(id("n" + (i - 1)), id("n" + i), "calls"));
            }
        }
        GraphSnapshot g = graph(nodes, links);
        ClaimResult r = check(g, "n0", "n10", 10, null);
        List<WitnessHop> path = WitnessPathValidator.validate(g, r, Set.of(id("n0")));
        assertThat(path).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(path.get(i)).isEqualTo(hop("n" + i, "n" + (i + 1), "calls"));
        }
        assertThat(check(g, "n0", "n10", 9, null).witnessPath()).as("one hop short: not confirmed").isNull();
    }

    @Test
    void ofTwoEqualLengthPathsTheFirstDiscoveredWins() {
        // a -> x -> t and a -> y -> t. a's links are inserted y first, so BFS discovers y first, and y's link to t
        // is the first hit at depth 2. Reversing the insertion order flips the served path.
        List<Artifact> nodes = List.of(m("a"), m("x"), m("y"), m("t"));
        GraphSnapshot yFirst = graph(nodes, List.of(link(id("a"), id("y"), "calls"), link(id("a"), id("x"), "calls"),
                link(id("x"), id("t"), "calls"), link(id("y"), id("t"), "calls")));
        assertThat(WitnessPathValidator.validate(yFirst, check(yFirst, "a", "t", null, null), Set.of(id("a"))))
                .containsExactly(hop("a", "y", "calls"), hop("y", "t", "calls"));
        GraphSnapshot xFirst = graph(nodes, List.of(link(id("a"), id("x"), "calls"), link(id("a"), id("y"), "calls"),
                link(id("x"), id("t"), "calls"), link(id("y"), id("t"), "calls")));
        assertThat(WitnessPathValidator.validate(xFirst, check(xFirst, "a", "t", null, null), Set.of(id("a"))))
                .containsExactly(hop("a", "x", "calls"), hop("x", "t", "calls"));
    }

    @Test
    void aNodeReachedTwiceKeepsTheParentThatDiscoveredItFirst() {
        // a -> p -> m, a -> q -> m, m -> t. Both p and q reach m at depth 2; p is expanded first, so m's parent is p
        // even though q's link to m is also scanned before t is found.
        List<Artifact> nodes = List.of(m("a"), m("p"), m("q"), m("mid"), m("t"));
        GraphSnapshot g = graph(nodes, List.of(link(id("a"), id("p"), "calls"), link(id("a"), id("q"), "calls"),
                link(id("q"), id("mid"), "calls"), link(id("p"), id("mid"), "calls"), link(id("mid"), id("t"), "calls")));
        assertThat(WitnessPathValidator.validate(g, check(g, "a", "t", null, null), Set.of(id("a"))))
                .containsExactly(hop("a", "p", "calls"), hop("p", "mid", "calls"), hop("mid", "t", "calls"));
    }

    @Test
    void anAmbiguousSubjectStartsThePathAtTheCandidateThatReaches() {
        // Two artifacts named "s": java.method:s1 has no links; java.method:s2 reaches t. Sorted candidates put s1
        // first, so a path anchored on candidateIds().get(0) would be wrong.
        Artifact s1 = artifact("java.method:s1", "java.method", "s", "app.S1#s()");
        Artifact s2 = artifact("java.method:s2", "java.method", "s", "app.S2#s()");
        GraphSnapshot g = graph(List.of(s1, s2, m("mid"), m("t")),
                List.of(link("java.method:s2", id("mid"), "calls"), link(id("mid"), id("t"), "calls")));
        ClaimResult r = check(g, "s", "t", null, null);
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.AMBIGUOUS);
        assertThat(WitnessPathValidator.validate(g, r, Set.of("java.method:s1", "java.method:s2")))
                .containsExactly(new WitnessHop("java.method:s2", id("mid"), "calls", LINK_EV), hop("mid", "t", "calls"));
    }

    @Test
    void anEdgeTypeFilterReturnsTheLongerAdmittedPath() {
        // a -writes-> t is shorter, but only calls are admitted.
        GraphSnapshot g = graph(List.of(m("a"), m("b"), m("t")), List.of(link(id("a"), id("t"), "writes"),
                link(id("a"), id("b"), "calls"), link(id("b"), id("t"), "calls")));
        ClaimResult r = check(g, "a", "t", null, List.of("calls"));
        assertThat(WitnessPathValidator.validate(g, r, Set.of(id("a"))))
                .containsExactly(hop("a", "b", "calls"), hop("b", "t", "calls"));
        assertThat(check(g, "a", "t", null, List.of("writes")).witnessPath()).containsExactly(hop("a", "t", "writes"));
    }

    @Test
    void aDefaultExcludedLinkIsNeverAHopWhenNoTypesAreNamed() {
        Link excluded = new Link(id("a") + ":imports:" + id("t"), id("a"), id("t"), "imports", Confidence.EXACT,
                "import", Map.of("defaultWalk", "exclude"), "test", "g", List.of(ev("api/link.java", 42)));
        GraphSnapshot withDetour = graph(List.of(m("a"), m("b"), m("t")),
                List.of(excluded, link(id("a"), id("b"), "calls"), link(id("b"), id("t"), "calls")));
        ClaimResult r = check(withDetour, "a", "t", null, null);
        assertThat(WitnessPathValidator.validate(withDetour, r, Set.of(id("a"))))
                .containsExactly(hop("a", "b", "calls"), hop("b", "t", "calls"));
        GraphSnapshot onlyExcluded = graph(List.of(m("a"), m("t")), List.of(excluded));
        ClaimResult none = check(onlyExcluded, "a", "t", null, null);
        assertThat(none.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(none.witnessPath()).isNull();
    }

    @Test
    void aSelfReachCarriesAnEmptyPath() {
        GraphSnapshot g = graph(List.of(m("a")), List.of());
        ClaimResult r = check(g, "a", "a", null, null);
        assertThat(WitnessPathValidator.validate(g, r, Set.of(id("a")))).isEmpty();
        assertThat(r.witnessPath()).isNotNull();
        assertThat(r.reason()).isEqualTo("subject and object are the same artifact: reached at depth 0");
    }

    @Test
    void aHopOnALinkWithoutEvidenceCarriesTheStructuralMarker() {
        Link bare = new Link(id("a") + ":calls:" + id("b"), id("a"), id("b"), "calls", Confidence.EXACT, "bare",
                Map.of(), "test", "g", List.of(new io.effective.retrieval.core.api.model.Evidence("test", null, null, null,
                        "src", "no location", Confidence.EXACT)));
        GraphSnapshot g = graph(List.of(m("a"), m("b"), m("t")), List.of(bare, link(id("b"), id("t"), "calls")));
        ClaimResult r = check(g, "a", "t", null, null);
        assertThat(WitnessPathValidator.validate(g, r, Set.of(id("a")))).containsExactly(
                new WitnessHop(id("a"), id("b"), "calls", ClaimEvidence.structural("link carries no source location")),
                hop("b", "t", "calls"));
    }

    @Test
    void noOtherVerdictCarriesAPath() {
        GraphSnapshot g = graph(List.of(m("a"), m("b"), m("island")), List.of(link(id("a"), id("b"), "calls")));
        assertThat(check(g, "a", "island", null, null).witnessPath()).isNull();
        assertThat(check(g, "a", "nowhere", null, null).witnessPath()).isNull();
        assertThat(check(g, "a", "b", null, List.of("undeclared-type")).witnessPath()).isNull();
        assertThat(evaluator.evaluate(g, registry(), null, links("a", "calls", "b")).witnessPath()).isNull();
        assertThat(evaluator.evaluate(g, registry(), null, hasKind("a", "java.method")).witnessPath()).isNull();
    }
}
