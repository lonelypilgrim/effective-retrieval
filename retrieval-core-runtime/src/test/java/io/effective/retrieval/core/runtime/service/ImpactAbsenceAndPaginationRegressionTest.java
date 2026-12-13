package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ImpactAbsenceAndPaginationRegressionTest extends GraphIntegrityFixture {
    @Test
    void impactBudgetCutoffAndPaginationDescribeOnlyTheKnownSubset() {
        wire(List.of(link("java.method:a", ORIGIN, "reads"), link("java.method:b", ORIGIN, "reads"), link("java.method:c", ORIGIN, "reads")));
        service.withTraceNodeBudget(3);

        ImpactResult known = service.impact(new ImpactQuery(ORIGIN, impactControls(10, Set.of()), null));
        ImpactResult first = service.impact(new ImpactQuery(ORIGIN, impactControls(1, Set.of()), null));
        ImpactResult last = service.impact(new ImpactQuery(ORIGIN, impactControls(1, Set.of()),
                first.pageInfo().cursor()));

        assertThat(known.impacted()).extracting(ImpactHop::artifactId).containsExactly("java.method:a", "java.method:b");
        assertThat(first.impacted()).isEqualTo(known.impacted().subList(0, 1));
        assertThat(last.impacted()).isEqualTo(known.impacted().subList(1, 2));
        assertThat(first.pageInfo().hasMore()).isTrue();
        assertThat(first.pageInfo().cursor()).isNotBlank();
        assertThat(last.pageInfo().hasMore()).isFalse();
        assertThat(last.pageInfo().cursor()).isNull();
        assertThat(last.continuation()).isNull();
        for (ImpactResult page : List.of(known, first, last)) {
            assertThat(page.freshnessState()).isEqualTo(known.freshnessState());
            assertThat(page.diagnostics()).extracting(Diagnostic::code, Diagnostic::severity, Diagnostic::generationId)
                    .contains(org.assertj.core.api.Assertions.tuple(IMPACT_CUTOFF, DiagnosticSeverity.WARN, GENERATION));
            assertThat(page.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.no_dependents");
        }
    }

    @Test
    void emptyCutoffAndCompleteAbsenceAreDifferentImpactResults() {
        wire(List.of(link("java.method:reader", ORIGIN, "reads")));
        service.withTraceNodeBudget(1);

        ImpactResult cutoff = service.impact(ORIGIN);
        ImpactResult complete = service.impact("java.method:reader");

        assertThat(cutoff.impacted()).isEmpty();
        assertThat(cutoff.pageInfo().hasMore()).isFalse();
        assertThat(cutoff.diagnostics()).extracting(Diagnostic::code)
                .contains(IMPACT_CUTOFF).doesNotContain("impact.no_dependents");
        assertThat(complete.impacted()).isEmpty();
        assertThat(complete.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.no_dependents").doesNotContain(IMPACT_CUTOFF);
    }


    @ParameterizedTest
    @ValueSource(ints = {-1, 0})
    void nonPositiveImpactBudgetAdmitsNoNode(int budget) {
        wire(List.of(link("java.method:reader", ORIGIN, "reads")));
        service.withTraceNodeBudget(budget);

        ImpactResult impact = service.impact(ORIGIN);

        assertThat(graph.edgeReads).isZero();
        assertThat(impact.impacted()).isEmpty();
        assertThat(impact.pageInfo().hasMore()).isFalse();
        assertThat(impact.diagnostics()).extracting(Diagnostic::code, Diagnostic::severity, Diagnostic::generationId)
                .contains(org.assertj.core.api.Assertions.tuple(IMPACT_CUTOFF, DiagnosticSeverity.WARN, GENERATION));
        assertThat(impact.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.no_dependents");
    }

    @Test
    void originAtCapacityWithAnUnknownScopeIsACompleteEmptyImpact() {
        wire(List.of(link("java.method:reader", ORIGIN, "reads"), link("java.method:caller", ORIGIN, "calls")));
        service.withTraceNodeBudget(1);

        ImpactResult result = service.impact(new ImpactQuery(ORIGIN, impactControls(10, Set.of("unknown_type")), null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.pageInfo().cursor()).isNull();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.no_dependents").doesNotContain(IMPACT_CUTOFF);
    }
}
