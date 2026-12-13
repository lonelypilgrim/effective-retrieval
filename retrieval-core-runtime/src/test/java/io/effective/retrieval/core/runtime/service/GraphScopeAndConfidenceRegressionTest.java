package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection.BOTH;
import static io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection.REVERSE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GraphScopeAndConfidenceRegressionTest extends GraphIntegrityFixture {
    @Test
    void overridesScopeDoesNotLeakCallsOrCallerMetadata() {
        wire(List.of(link("java.method:impl", ORIGIN, "overrides"), link("java.method:caller", "java.method:impl", "calls", Confidence.HEURISTIC),
                link("java.method:direct", ORIGIN, "calls", Confidence.MANUAL)));

        var result = service.traverse(query(null, 3, 10, Set.of("overrides"), REVERSE));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, "java.method:impl"));
        assertThat(result.paths().getFirst().linkTypes()).containsExactly("overrides");
        assertThat(result.callerVia()).isEmpty();
        assertThat(result.callerConfidences()).isEmpty();
        assertThat(service.impact(new ImpactQuery(ORIGIN, impactControls(10, Set.of("overrides")), null))
                .impacted()).extracting(ImpactHop::artifactId).containsExactly("java.method:impl");
    }

    @Test
    void allowedMixedPathUsesStoredEdgesAndSeparateCallerConfidence() {
        wire(List.of(link("java.method:impl", ORIGIN, "overrides"), link("java.method:caller", "java.method:impl", "calls", Confidence.HEURISTIC),
                link("java.method:direct", ORIGIN, "calls", Confidence.MANUAL)));

        var result = service.traverse(query(null, 2, 10, Set.of("calls", "overrides"), REVERSE));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, "java.method:impl"), List.of(ORIGIN, "java.method:direct"),
                        List.of(ORIGIN, "java.method:impl", "java.method:caller"));
        var path = result.paths().getLast();
        assertThat(path.linkTypes()).containsExactly("overrides", "calls");
        assertThat(path.totalConfidence()).isCloseTo(0.6, within(1e-6));
        assertThat(path.sourceLocations()).isEmpty();
        assertThat(path.linkReasons()).isEmpty();
        assertThat(result.callerConfidences()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.method:caller", Confidence.INFERRED, "java.method:direct", Confidence.MANUAL));
        assertThat(result.callerVia()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.method:caller", "overrides", "java.method:direct", "calls"));

        var callsOnly = service.traverse(query(null, 2, 10, Set.of("calls"), REVERSE));
        assertThat(callsOnly.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, "java.method:direct"));
        assertThat(callsOnly.callerConfidences()).containsExactlyEntriesOf(Map.of("java.method:direct", Confidence.MANUAL));
        assertThat(callsOnly.callerVia()).containsExactlyEntriesOf(Map.of("java.method:direct", "calls"));
    }

    @ParameterizedTest
    @CsvSource({
            "REVERSE, false, 3, 10, 4, false",
            "REVERSE, true, 3, 4, 4, false",
            "REVERSE, true, 3, 3, 3, true",
            "REVERSE, false, 2, 10, 3, false",
            "BOTH, true, 3, 10, 4, false"
    })
    void existingAllowedDiscoveryPathsAndMetadataStayExact(
            RetrievalService.TraverseDirection direction, boolean scoped, int depth, int limit,
            int expectedSize, boolean truncated) {
        wire(List.of(link("java.method:middle", ORIGIN, "overrides", Confidence.INFERRED),
                link("java.method:impl", "java.method:middle", "overrides", Confidence.MANUAL),
                link("java.method:caller", "java.method:impl", "calls", Confidence.HEURISTIC),
                link("java.method:direct", ORIGIN, "calls", Confidence.MANUAL)));

        var result = service.traverse(query(null, depth, limit,
                scoped ? Set.of("calls", "overrides") : Set.of(), direction));

        List<List<String>> ids = List.of(List.of(ORIGIN, "java.method:middle"), List.of(ORIGIN, "java.method:direct"),
                List.of(ORIGIN, "java.method:middle", "java.method:impl"), List.of(ORIGIN, "java.method:middle", "java.method:impl", "java.method:caller"));
        List<List<String>> types = List.of(List.of("overrides"), List.of("calls"),
                List.of("overrides", "overrides"), List.of("overrides", "overrides", "calls"));
        List<Double> scores = List.of(0.8, 0.9, 0.72, 0.432);
        assertThat(result.truncated()).isEqualTo(truncated);
        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactlyElementsOf(ids.subList(0, expectedSize));
        assertThat(result.paths()).extracting(RetrievalService.TraversePath::linkTypes)
                .containsExactlyElementsOf(types.subList(0, expectedSize));
        for (int i = 0; i < expectedSize; i++) {
            assertThat(result.paths().get(i).totalConfidence()).isCloseTo(scores.get(i), within(1e-6));
        }
        Map<String, String> via = direction == BOTH ? Map.of() : depth == 2
                ? Map.of("java.method:direct", "calls") : Map.of("java.method:direct", "calls", "java.method:caller", "overrides");
        Map<String, Confidence> confidences = direction == BOTH ? Map.of() : depth == 2
                ? Map.of("java.method:direct", Confidence.MANUAL) : Map.of("java.method:direct", Confidence.MANUAL,
                        "java.method:caller", Confidence.INFERRED);
        assertThat(result.callerVia()).containsExactlyInAnyOrderEntriesOf(via);
        assertThat(result.callerConfidences()).containsExactlyInAnyOrderEntriesOf(confidences);
    }

    @Test
    void anUnknownExplicitScopeDoesNotBecomeUnrestricted() {
        wire(List.of(link("java.method:direct", ORIGIN, "calls"), link("java.method:reader", ORIGIN, "reads")));

        var paths = service.traverse(query(null, 2, 10, Set.of("unknown_type"), REVERSE));
        ImpactResult impact = service.impact(new ImpactQuery(ORIGIN, impactControls(10, Set.of("unknown_type")), null));

        assertThat(paths.paths()).isEmpty();
        assertThat(paths.callerConfidences()).isEmpty();
        assertThat(paths.callerVia()).isEmpty();
        assertThat(impact.impacted()).isEmpty();
        assertThat(impact.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.no_dependents").doesNotContain(IMPACT_CUTOFF);
    }


    @ParameterizedTest
    @CsvSource({
            "overrides, impl:overrides",
            "calls, direct:calls",
            "overrides+calls, direct:calls impl:overrides caller:overrides",
            "unrestricted, direct:calls impl:overrides reader:reads caller:overrides"
    })
    void impactKeepsOnlyScopeEligibleProvenance(String scope, String expected) {
        wire(List.of(link("java.method:impl", ORIGIN, "overrides"), link("java.method:caller", "java.method:impl", "calls", Confidence.HEURISTIC),
                link("java.method:direct", ORIGIN, "calls", Confidence.MANUAL), link("java.method:reader", ORIGIN, "reads")));
        Set<String> types = scope.equals("unrestricted") ? Set.of() : Set.of(scope.split("[+]"));

        ImpactResult result = service.impact(new ImpactQuery(ORIGIN, impactControls(10, types), null));

        assertThat(result.impacted()).extracting(hop -> hop.artifactId().substring("java.method:".length()) + ":" + hop.linkType())
                .containsExactlyInAnyOrder(expected.split(" "));
    }
}
