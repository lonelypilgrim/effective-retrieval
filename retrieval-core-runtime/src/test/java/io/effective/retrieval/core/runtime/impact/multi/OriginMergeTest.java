package io.effective.retrieval.core.runtime.impact.multi;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 531 (T005, plan D3): the merge of full per-origin contributions, pure. */
class OriginMergeTest {

    private static final Comparator<ImpactHop> ORDER = Comparator.comparingInt(ImpactHop::hopDistance)
            .thenComparing(ImpactHop::artifactId);

    @Test
    void aCallerSharedByTwoOriginsIsOneRowReachedFromBoth() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("x:C", 1, "calls")),
                contribution("o:B", hop("x:C", 1, "calls"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).singleElement().satisfies(row -> {
            assertThat(row.artifactId()).isEqualTo("x:C");
            assertThat(row.reachedFrom()).containsExactly("o:A", "o:B");
        });
    }

    @Test
    void anEqualDistanceTieKeepsTheAscendingFirstOriginsRowContent() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("x:C", 2, "calls")),
                contribution("o:B", hop("x:C", 2, "references_type"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).singleElement().satisfies(row -> {
            assertThat(row.linkType()).isEqualTo("calls");
            assertThat(row.reachedFrom()).containsExactly("o:A", "o:B");
        });
    }

    @Test
    void theNearestDistanceWinsAndOnlyTheNearestOriginsAreListed() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("x:C", 3, "calls")),
                contribution("o:B", hop("x:C", 1, "references_type"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).singleElement().satisfies(row -> {
            assertThat(row.hopDistance()).isEqualTo(1);
            assertThat(row.linkType()).isEqualTo("references_type");
            assertThat(row.reachedFrom()).containsExactly("o:B");
        });
    }

    @Test
    void aFartherOriginAfterTheNearestOneIsNotListedInReachedFrom() {
        // The nearer origin sorts first, so a farther contribution arrives after the kept row (sabotage S2).
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("x:C", 1, "calls")),
                contribution("o:B", hop("x:C", 2, "calls")),
                contribution("o:D", hop("x:C", 1, "references_type"))), Set.of("o:A", "o:B", "o:D"), ORDER);

        assertThat(result.rows()).singleElement().satisfies(row -> {
            assertThat(row.hopDistance()).isEqualTo(1);
            assertThat(row.linkType()).isEqualTo("calls");
            assertThat(row.reachedFrom()).containsExactly("o:A", "o:D");
        });
    }

    @Test
    void anOriginReachedByAnotherIsNotARowButCarriesReachedBy() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("o:B", 1, "calls"), hop("x:C", 2, "calls")),
                contribution("o:B", hop("x:C", 1, "calls"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).extracting(ImpactHop::artifactId).containsExactly("x:C");
        assertThat(result.reachedBy()).containsEntry("o:B", List.of("o:A"));
        assertThat(result.reachedBy().getOrDefault("o:A", List.of())).isEmpty();
    }

    @Test
    void anOriginWhoseOwnWalkReturnsToItIsNeitherARowNorItsOwnReacher() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("o:A", 2, "calls"), hop("x:C", 1, "calls")),
                contribution("o:B", hop("o:A", 1, "calls"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).extracting(ImpactHop::artifactId).containsExactly("x:C");
        assertThat(result.reachedBy()).containsExactly(Map.entry("o:A", List.of("o:B")));
    }

    @Test
    void rowsAreSortedByTheSingleOriginOrderAfterTheMerge() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("x:Z", 1, "calls"), hop("x:M", 2, "calls")),
                contribution("o:B", hop("x:A", 1, "calls"))), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).extracting(ImpactHop::artifactId).containsExactly("x:A", "x:Z", "x:M");
    }

    @Test
    void theOnlyDependentBeingAnotherOriginIsNotAnHonestZero() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                contribution("o:A", hop("o:B", 1, "calls")),
                contribution("o:B")), Set.of("o:A", "o:B"), ORDER);

        assertThat(result.rows()).isEmpty();
        assertThat(result.everyContributionEmpty()).isFalse();
    }

    @Test
    void everyContributionEmptyIsTheHonestZeroCase() {
        OriginMerge.Result result = OriginMerge.merge(List.of(contribution("o:A"), contribution("o:B")),
                Set.of("o:A", "o:B"), ORDER);

        assertThat(result.everyContributionEmpty()).isTrue();
    }

    @Test
    void diagnosticsAreAggregatedPerCodeNamingEveryAffectedOrigin() {
        OriginMerge.Result result = OriginMerge.merge(List.of(
                new OriginMerge.Contribution("o:A", List.of(), List.of(
                        diagnostic("impact.search_budget_exhausted", "o:A", Map.of()),
                        diagnostic("impact.depth_limit_reached", "o:A", Map.of("maxDepth", 3)))),
                new OriginMerge.Contribution("o:B", List.of(), List.of(
                        diagnostic("impact.search_budget_exhausted", "o:B", Map.of())))),
                Set.of("o:A", "o:B"), ORDER);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.search_budget_exhausted", "impact.depth_limit_reached");
        assertThat(result.diagnostics().get(0).affectedArtifactIds()).containsExactly("o:A", "o:B");
        assertThat(result.diagnostics().get(0).message()).contains("2 origin");
        assertThat(result.diagnostics().get(1).affectedArtifactIds()).containsExactly("o:A");
        assertThat(result.diagnostics().get(1).details()).containsEntry("maxDepth", 3);
    }

    @Test
    void aRowObjectKeepsItsContributedContentApartFromReachedFrom() {
        ImpactHop contributed = new ImpactHop("x:C", "java.method", "c", 1, "calls", "src/C.java:L3-L9",
                Confidence.EXACT, "o:A#m()", List.of("CALL"), List.of("x:C#n()"), Map.of("k", "v"));
        OriginMerge.Result result = OriginMerge.merge(List.of(
                new OriginMerge.Contribution("o:A", List.of(contributed), List.of())), Set.of("o:A"), ORDER);

        assertThat(result.rows()).singleElement().isEqualTo(contributed.withReachedFrom(List.of("o:A")));
    }

    private static OriginMerge.Contribution contribution(String origin, ImpactHop... rows) {
        return new OriginMerge.Contribution(origin, List.of(rows), List.of());
    }

    private static ImpactHop hop(String id, int distance, String linkType) {
        return new ImpactHop(id, "java.method", id, distance, linkType, null, Confidence.EXACT, null, null, null,
                null);
    }

    private static Diagnostic diagnostic(String code, String origin, Map<String, Object> details) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, code + " for " + origin, List.of(origin), null,
                List.of(), "remedy", "generation-1", "core-runtime", details);
    }
}
