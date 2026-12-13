package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T003, FR-001/FR-002): {@code originLocation} is an additive, last-position component. The
 * pre-512 canonical form leaves it absent, and every copier carries it unchanged, together with every other
 * component, so no rebuild can drop it silently.
 */
class ImpactResultOriginLocationTest {

    private static final SourceLocation LOC = new SourceLocation(
            "src/main/java/com/acme/inventory/InventoryService.java", 5, 31,
            RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
    private static final PageInfo PAGE = new PageInfo(3, 1, true, 2, "cursor-1", 120, 30);
    private static final UncertaintyView UNCERTAINTY = new UncertaintyView(true, 0, 0, List.of(), List.of(), 0,
            List.of(), false, 0, null, null);
    private static final List<KindCount> HISTOGRAM = List.of(new KindCount("java.class", 3));

    @Test
    void preFiveTwelveCanonicalForm_hasNoOriginLocation() {
        ImpactResult result = new ImpactResult("java.class:com.acme.inventory.InventoryService", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of(), null, PAGE, UNCERTAINTY, HISTOGRAM);

        assertThat(result.originLocation()).isNull();
    }

    @Test
    void withOriginLocation_setsItAndKeepsEverythingElse() {
        ImpactResult base = full(null);

        ImpactResult located = base.withOriginLocation(LOC);

        assertThat(located.originLocation()).isEqualTo(LOC);
        assertThat(located).isEqualTo(full(LOC));
    }

    @Test
    void everyCopierCarriesOriginLocation() {
        ImpactResult located = full(LOC);
        PageInfo otherPage = new PageInfo(9, 2, false, 0, null, 10, 3);
        List<KindCount> otherHistogram = List.of(new KindCount("java.method", 1));
        UncertaintyView otherUncertainty = new UncertaintyView(false, 1, 0, List.of(), List.of(), 0, List.of(),
                false, 0, null, null);

        assertThat(located.withPageInfo(otherPage).originLocation()).isEqualTo(LOC);
        assertThat(located.withUncertainty(otherUncertainty).originLocation()).isEqualTo(LOC);
        assertThat(located.withImpactedKindHistogram(otherHistogram).originLocation()).isEqualTo(LOC);
        assertThat(located.withDiagnostics(List.of()).originLocation()).isEqualTo(LOC);
    }

    @Test
    void withDiagnostics_replacesOnlyTheDiagnostics() {
        ImpactResult located = full(LOC);
        Diagnostic added = new Diagnostic("index.indexing_in_progress", DiagnosticSeverity.INFO, "indexing",
                List.of(), null, List.of(), null, "gen-1", "test", Map.of());

        ImpactResult rewritten = located.withDiagnostics(List.of(added));

        assertThat(rewritten.diagnostics()).containsExactly(added);
        assertThat(rewritten.pageInfo()).isEqualTo(PAGE);
        assertThat(rewritten.uncertainty()).isEqualTo(UNCERTAINTY);
        assertThat(rewritten.impactedKindHistogram()).isEqualTo(HISTOGRAM);
        assertThat(rewritten.responseConfidence()).isEqualTo(located.responseConfidence());
        assertThat(rewritten.continuation()).isEqualTo(located.continuation());
        assertThat(rewritten.impacted()).isEqualTo(located.impacted());
        assertThat(rewritten.freshnessState()).isEqualTo(located.freshnessState());
        assertThat(rewritten.withDiagnostics(located.diagnostics())).isEqualTo(located);
    }

    private static ImpactResult full(SourceLocation originLocation) {
        ImpactHop hop = new ImpactHop("java.class:com.acme.inventory.InventoryController", "java.class",
                "com.acme.inventory.InventoryController", 1, "calls",
                "src/main/java/com/acme/inventory/InventoryController.java:L1-L9", Confidence.EXACT);
        Diagnostic cycle = new Diagnostic("impact.cycle_detected", DiagnosticSeverity.INFO, "cycle", List.of(),
                null, List.of(), null, "gen-1", "test", Map.of());
        ContinuationMetadata continuation = new ContinuationMetadata("cursor-1", 1, null, List.of(), true,
                List.of(), null);
        return new ImpactResult("java.class:com.acme.inventory.InventoryService", List.of(hop),
                GenerationFreshnessState.CURRENT, continuation, List.of(cycle), null, PAGE, UNCERTAINTY, HISTOGRAM,
                originLocation);
    }
}
