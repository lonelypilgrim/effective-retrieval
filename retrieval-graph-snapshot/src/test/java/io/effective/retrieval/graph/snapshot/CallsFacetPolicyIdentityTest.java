package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMay;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.injects;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.methodRefMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.overrides;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.snapshot;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.unlabelled;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343 — the NULL-POLICY IDENTITY proof.
 *
 * <p>This is the test that keeps two unrelated surfaces intact. {@code findImpactedScoped} is private and
 * reached by three production callers; only ONE of them is a flagship {@code calls} walk. The other two —
 * {@code ReviewContextAssembler} ({@code assemble_review_context}) and {@code GraphSmellService}
 * ({@code detect_smells}) — arrive through the 3-arg {@code findImpacted}, which passes a {@code null}
 * policy.
 *
 * <p>Had the seam been built from two defaulted booleans, {@code false} would have meant "filter ON" and
 * both of those surfaces would have silently narrowed, with no spec authority and no golden. The fixture
 * below deliberately contains {@code may} and {@code method-ref} edges — precisely the edges a
 * default-filtered walk would drop — so an identity here is a real claim rather than a vacuous one.
 *
 * <p>{@code CallsFacetReviewSmellIdentityTest} in {@code retrieval-core-runtime} carries the same claim at
 * the two real call sites; this one pins the seam itself.
 */
class CallsFacetPolicyIdentityTest {

    private final GraphTraversalService traversal = new GraphTraversalService();

    private static final String SUBJECT = "m:Subject#run";

    /** Every edge shape that a default policy would treat differently, on one subject. */
    private static GraphSnapshot mixedFixture() {
        return snapshot(List.of(
                directMust("m:KeptCaller", SUBJECT),
                methodRefMust("m:MethodRefCaller", SUBJECT),
                directMay("m:FallbackCaller", SUBJECT),
                unlabelled("m:UnlabelledCaller", SUBJECT),
                injects("m:Injector", SUBJECT),
                overrides("m:Overrider", SUBJECT)));
    }

    @Test
    @DisplayName("3-arg findImpacted (review + smells path) returns EVERY caller, filters or not")
    void threeArgFindImpactedIsUnfiltered() {
        GraphSnapshot snapshot = mixedFixture();

        List<String> hops = ids(traversal.findImpacted(snapshot, SUBJECT, 3).hops());

        // All five reverse edges cross. If this list ever shrinks, assemble_review_context and
        // detect_smells have been narrowed by a feature that had no authority to touch them.
        assertThat(hops).containsExactlyInAnyOrder("m:KeptCaller", "m:MethodRefCaller",
                "m:FallbackCaller", "m:UnlabelledCaller", "m:Injector", "m:Overrider");
    }

    @Test
    @DisplayName("an EXPLICIT null policy equals the 3-arg walk hop-for-hop")
    void explicitNullPolicyEqualsTheLegacyWalk() {
        GraphSnapshot snapshot = mixedFixture();

        List<String> legacy = ids(traversal.findImpacted(snapshot, SUBJECT, 3).hops());
        List<String> nullPolicy = ids(traversal.findImpacted(snapshot, SUBJECT, 3, null, null).hops());

        assertThat(nullPolicy).isEqualTo(legacy);
    }

    @Test
    @DisplayName("null is NOT the same as a default policy — the identity claim is falsifiable")
    void nullDiffersFromDefaultsSoTheIdentityIsNotVacuous() {
        GraphSnapshot snapshot = mixedFixture();

        List<String> nullPolicy = ids(traversal.findImpacted(snapshot, SUBJECT, 3, null, null).hops());
        List<String> defaulted = ids(traversal.findImpacted(snapshot, SUBJECT, 3, null,
                CallsFacetPolicy.defaults()).hops());

        // Without this cell the identity test above would still pass if the policy did nothing at all.
        assertThat(defaulted).doesNotContain("m:MethodRefCaller", "m:FallbackCaller");
        assertThat(nullPolicy).contains("m:MethodRefCaller", "m:FallbackCaller");
        assertThat(defaulted).isNotEqualTo(nullPolicy);
    }

    @Test
    @DisplayName("the polymorphic union's 6-arg overload is likewise unfiltered")
    void unionSixArgOverloadIsUnfiltered() {
        GraphSnapshot snapshot = mixedFixture();

        PolymorphicCallerUnion.UnionResult legacy = new PolymorphicCallerUnion().compute(snapshot, SUBJECT,
                PolymorphicCallerUnion.Mode.CALLER_ENUMERATION, 3,
                GraphTraversalService.DEFAULT_MAX_VISITED_NODES, Set.of());
        PolymorphicCallerUnion.UnionResult nullPolicy = new PolymorphicCallerUnion().compute(snapshot,
                SUBJECT, PolymorphicCallerUnion.Mode.CALLER_ENUMERATION, 3,
                GraphTraversalService.DEFAULT_MAX_VISITED_NODES, Set.of(), null);

        assertThat(nullPolicy.members()).isEqualTo(legacy.members());
        assertThat(legacy.members()).extracting(PolymorphicCallerUnion.Member::artifactId)
                .contains("m:MethodRefCaller", "m:FallbackCaller");
    }

    // ---- the policy predicate itself -------------------------------------------------------------

    @Test
    @DisplayName("a non-`calls` link is never consulted, whatever its fields say")
    void nonCallsLinksAreNeverConsulted() {
        // The `injects` fixture deliberately carries invocationForm=method-ref AND targetResolution=may.
        // A predicate that read the FIELDS before checking the TYPE would drop it.
        Link injectsEdge = injects("m:Injector", SUBJECT);
        assertThat(injectsEdge.fields()).containsEntry("invocationForm", "method-ref");
        assertThat(injectsEdge.fields()).containsEntry("targetResolution", "may");

        assertThat(CallsFacetPolicy.keep(CallsFacetPolicy.defaults(), injectsEdge)).isTrue();
        assertThat(CallsFacetPolicy.keep(new CallsFacetPolicy(false, false), overrides("m:O", SUBJECT)))
                .isTrue();
    }

    @Test
    @DisplayName("keep(null, link) is true for every link shape")
    void nullPolicyKeepsEverything() {
        for (Link link : List.of(directMust("a", "b"), methodRefMust("a", "b"), directMay("a", "b"),
                unlabelled("a", "b"), injects("a", "b"), overrides("a", "b"))) {
            assertThat(CallsFacetPolicy.keep(null, link))
                    .as("null policy must keep %s", link.type() + "/" + link.fields())
                    .isTrue();
        }
    }

    private static List<String> ids(List<ImpactHop> hops) {
        return hops.stream().map(ImpactHop::artifactId).toList();
    }
}
