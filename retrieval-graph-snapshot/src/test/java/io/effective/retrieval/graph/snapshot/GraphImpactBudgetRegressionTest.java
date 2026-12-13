package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GraphImpactBudgetRegressionTest {
    private static final String ORIGIN = "java.method:origin";
    private final GraphTraversalService traversal = new GraphTraversalService();

    @ParameterizedTest
    @CsvSource({
            "-1, 0, true, ''",
            "0, 0, true, ''",
            "1, 1, true, ''",
            "2, 2, true, a",
            "3, 3, true, a b",
            "4, 4, false, a b c",
            "5, 4, false, a b c"
    })
    void countsNonCallDependentsAgainstTheOriginInclusiveBudget(
            int budget, int visited, boolean exhausted, String expectedIds) {
        GraphSnapshot graph = snapshot(link("java.method:c", ORIGIN, "reads"), link("java.method:a", ORIGIN, "reads"),
                link("java.method:b", ORIGIN, "reads"));

        ImpactTraversalResult result = traversal.findImpactedPolymorphic(graph, ORIGIN, 1, budget, Set.of());

        assertThat(result.nodesVisited()).isEqualTo(visited);
        assertThat(result.budgetExhausted()).isEqualTo(exhausted);
        List<String> expected = expectedIds.isEmpty() ? List.of() : Stream.of(expectedIds.split(" ")).map(id -> "java.method:" + id).toList();
        assertThat(result.hops()).extracting(ImpactHop::artifactId).containsExactlyElementsOf(expected);
        assertThat(result.hops()).allSatisfy(hop -> {
            assertThat(hop.hopDistance()).isEqualTo(1);
            assertThat(hop.linkType()).isEqualTo("reads");
            assertThat(hop.confidence()).isEqualTo(Confidence.EXACT);
        });
    }

    @Test
    void overlappingBaseAndUnionMembersSpendOneSharedBudget() {
        GraphSnapshot graph = snapshot(link("java.method:read", ORIGIN, "reads"), link("java.method:impl", ORIGIN, "overrides"),
                link("java.method:indirect", "java.method:impl", "calls"), link("java.method:direct", ORIGIN, "calls"));

        ImpactTraversalResult bounded = traversal.findImpactedPolymorphic(graph, ORIGIN, 2, 4, Set.of());
        ImpactTraversalResult exactFit = traversal.findImpactedPolymorphic(graph, ORIGIN, 2, 5, Set.of());

        assertThat(bounded.nodesVisited()).isEqualTo(4);
        assertThat(bounded.budgetExhausted()).isTrue();
        assertThat(bounded.hops())
                .extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType, ImpactHop::confidence)
                .containsExactly(tuple("java.method:direct", 1, "calls", Confidence.EXACT),
                        tuple("java.method:impl", 1, "overrides", Confidence.EXACT),
                        tuple("java.method:indirect", 2, "overrides", Confidence.INFERRED));
        assertThat(exactFit.nodesVisited()).isEqualTo(5);
        assertThat(exactFit.budgetExhausted()).isFalse();
        assertThat(exactFit.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("java.method:direct", "java.method:impl", "java.method:read", "java.method:indirect");
    }

    @Test
    void existingLegacyWalkRetainsItsScopedReverseChain() {
        GraphSnapshot graph = snapshot(link("java.method:read", ORIGIN, "reads"), link("java.method:upstream", "java.method:read", "reads"),
                link("java.method:excluded", "java.method:read", "calls"));

        ImpactTraversalResult result = traversal.findImpacted(graph, ORIGIN, 2, Set.of("reads"));

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType)
                .containsExactly(tuple("java.method:read", 1, "reads"), tuple("java.method:upstream", 2, "reads"));
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isZero();
    }


    @Test
    void scopeRejectionsDoNotSpendTheLastAdmission() {
        GraphSnapshot graph = snapshot(link("java.method:a-rejected", ORIGIN, "calls"),
                link("java.method:b-rejected", ORIGIN, "calls"), link("java.method:c-rejected", ORIGIN, "calls"),
                link("java.method:z-allowed", ORIGIN, "reads"));

        ImpactTraversalResult result = traversal.findImpactedPolymorphic(graph, ORIGIN, 1, 2, Set.of("reads"));

        assertThat(result.nodesVisited()).isEqualTo(2);
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType)
                .containsExactly(tuple("java.method:z-allowed", 1, "reads"));
    }


    @Test
    void callsFacetRejectionsDoNotSpendTheLastAdmission() {
        GraphSnapshot graph = snapshot(facetedCall("java.method:a-rejected"), facetedCall("java.method:b-rejected"),
                facetedCall("java.method:c-rejected"), link("java.method:z-allowed", ORIGIN, "calls"));

        ImpactTraversalResult result = traversal.findImpactedPolymorphic(
                graph, ORIGIN, 1, 2, Set.of(), false, CallsFacetPolicy.defaults());

        assertThat(result.nodesVisited()).isEqualTo(2);
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.hops()).extracting(ImpactHop::artifactId).containsExactly("java.method:z-allowed");
    }

    private static Link facetedCall(String from) {
        return new Link(from + ":calls:" + ORIGIN, from, ORIGIN, "calls", Confidence.EXACT,
                "fixture", Map.of("targetResolution", "may"), "fixture", "g", evidence());
    }

    private static GraphSnapshot snapshot(Link... links) {
        List<Artifact> artifacts = Stream.of(links).flatMap(link -> Stream.of(link.sourceId(), link.targetId()))
                .distinct()
                .map(id -> new Artifact(id, "java.method", "fixture", id, id, "Fixture " + id, "",
                        "src/Fixture.java", Map.of(), "fixture", "g", evidence()))
                .toList();
        return new GraphSnapshotStore().build("g", "g", artifacts, List.of(links));
    }

    private static Link link(String source, String target, String type) {
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "fixture", "g", evidence());
    }

    private static List<Evidence> evidence() {
        return List.of(new Evidence("fixture", "src/Fixture.java", 1, 1, "", "graph fixture",
                Confidence.EXACT));
    }
}
