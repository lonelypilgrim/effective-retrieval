package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection.BOTH;
import static io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection.FORWARD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TargetTraversalBudgetRegressionTest extends GraphIntegrityFixture {
    @Test
    void targetRetainsAdmittedPathWhenFanOutExhaustsCandidateBudget() {
        List<Link> links = new ArrayList<>();
        links.add(link(ORIGIN, TARGET, "calls", Confidence.HEURISTIC));
        for (int i = 0; i < 300; i++) {
            links.add(link(ORIGIN, "java.method:neighbor-" + i, "calls"));
        }
        wire(links);
        service.withTraceNodeBudget(2);

        var result = service.traverse(query(TARGET, 2, 2, Set.of(), FORWARD));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, TARGET));
        var path = result.paths().getFirst();
        assertThat(path.linkTypes()).containsExactly("calls");
        assertThat(path.sourceLocations()).containsExactly("src/origin.java", "src/target.java");
        assertThat(path.linkReasons()).containsExactly("origin calls target");
        assertThat(path.totalConfidence()).isCloseTo(0.6, within(1e-6));
        assertThat(graph.edgeReads).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
    }

    @ParameterizedTest
    @CsvSource({"31, false", "32, true"})
    void countsRejectedEdgesBeforeReadingPastTheExactLimit(int rejected, boolean cutoff) {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < rejected; i++) {
            links.add(link(ORIGIN, "java.method:filtered-" + i, "reads"));
        }
        links.add(link(ORIGIN, TARGET, "calls"));
        wire(links);
        service.withTraceNodeBudget(2);

        var result = service.traverse(query(TARGET, 2, 1, Set.of("calls"), FORWARD));

        assertThat(graph.edgeReads).isEqualTo(32);
        assertThat(result.truncated()).isEqualTo(cutoff);
        if (cutoff) {
            assertThat(result.paths()).isEmpty();
            assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
            assertThat(result.whyNot().code()).isEqualTo("search_budget_exhausted");
        } else {
            assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                    .containsExactly(List.of(ORIGIN, TARGET));
            assertThat(result.diagnostics()).doesNotContain(TRACE_CUTOFF);
        }
    }

    @Test
    void bothDirectionsShareOneEdgeReadAllowance() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            links.add(link(ORIGIN, "java.method:out-" + i, "reads"));
            links.add(link("java.method:in-" + i, ORIGIN, "reads"));
        }
        links.add(link(TARGET, ORIGIN, "calls"));
        wire(links);
        service.withTraceNodeBudget(2);

        var result = service.traverse(query(TARGET, 1, 1, Set.of("calls"), BOTH));

        assertThat(graph.forwardReads).isEqualTo(20);
        assertThat(graph.edgeReads - graph.forwardReads).isEqualTo(12);
        assertThat(result.paths()).isEmpty();
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
    }

    @Test
    void stopsAtExtraPathWithoutRestartOrExpandingTheRemainingFrontier() {
        wire(List.of(link(ORIGIN, "java.method:a", "calls"), link(ORIGIN, "java.method:b", "calls"),
                link(ORIGIN, "java.method:c", "calls"), link(ORIGIN, "java.method:d", "calls"),
                link("java.method:a", TARGET, "calls"), link("java.method:b", TARGET, "calls"), link("java.method:c", TARGET, "calls"),
                link("java.method:d", "java.method:tail", "calls"), link("java.method:tail", TARGET, "calls")));

        var result = service.traverse(query(TARGET, 3, 2, Set.of(), FORWARD));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, "java.method:a", TARGET), List.of(ORIGIN, "java.method:b", TARGET));
        assertThat(graph.opens).containsEntry(ORIGIN, 1).doesNotContainKey("java.method:tail");
        assertThat(graph.edgeReads).isEqualTo(8);
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).doesNotContain(TRACE_CUTOFF);
    }

    @Test
    void exactPathCapacityKeepsConvergentRoutesWithoutAnOverflowCutoff() {
        wire(List.of(link(ORIGIN, "java.method:a", "calls"), link(ORIGIN, "java.method:b", "calls"),
                link("java.method:a", "java.method:junction", "calls"), link("java.method:b", "java.method:junction", "calls"),
                link("java.method:junction", TARGET, "calls")));
        service.withTraceNodeBudget(Integer.MAX_VALUE);

        var result = service.traverse(query(TARGET, 3, 2, Set.of(), FORWARD));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, "java.method:a", "java.method:junction", TARGET),
                        List.of(ORIGIN, "java.method:b", "java.method:junction", TARGET));
        assertThat(result.truncated()).isFalse();
        assertThat(result.diagnostics()).doesNotContain(TRACE_CUTOFF);
    }


    @ParameterizedTest
    @ValueSource(ints = {-1, 0})
    void nonPositiveTargetBudgetAdmitsNoCandidate(int budget) {
        wire(List.of(link(ORIGIN, TARGET, "calls")));
        service.withTraceNodeBudget(budget);

        var result = service.traverse(query(TARGET, 2, 1, Set.of(), FORWARD));

        assertThat(graph.edgeReads).isZero();
        assertThat(result.paths()).isEmpty();
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
        assertThat(result.whyNot().code()).isEqualTo("search_budget_exhausted");
    }

    @Test
    void cyclicEdgesStillConsumeTheReadAllowance() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            links.add(link(ORIGIN, ORIGIN, "fixture.self_" + i));
        }
        links.add(link(ORIGIN, TARGET, "calls"));
        wire(links);
        service.withTraceNodeBudget(2);

        var result = service.traverse(query(TARGET, 2, 1, Set.of(), FORWARD));

        assertThat(graph.edgeReads).isEqualTo(32);
        assertThat(result.paths()).isEmpty();
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
    }

    @Test
    void workCutoffWhileCheckingForAnExtraPathStaysVisible() {
        wire(List.of(link(ORIGIN, TARGET, "calls"), link(ORIGIN, "java.method:tail", "calls"),
                link("java.method:tail", TARGET, "calls")));
        service.withTraceNodeBudget(3);

        var result = service.traverse(query(TARGET, 2, 1, Set.of(), FORWARD));

        assertThat(result.paths()).extracting(RetrievalService.TraversePath::artifactIds)
                .containsExactly(List.of(ORIGIN, TARGET));
        assertThat(graph.edgeReads).isEqualTo(3);
        assertThat(result.truncated()).isTrue();
        assertThat(result.diagnostics()).contains(TRACE_CUTOFF);
    }
}
