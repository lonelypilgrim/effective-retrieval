package io.effective.retrieval.core.runtime.quality;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel.LinkResolution;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 264 (T005/T006): the pure-aggregate matrix for {@link LinkResolutionReadModel}. Every case pins
 * EXACT values — counts, the {@code resolutionRate} string, the DENSE full-taxonomy {@code reasonCounts}
 * map (sorted, explicit {@code 0}s incl. the reserved code), the SPARSE {@code byLinkType} mirror, the
 * {@code droppedReason} rule, the {@code unavailableReason} per state, and the FR-004/FR-005/FR-014 state
 * precedence. No {@code size > 0}-only assertions.
 */
class LinkResolutionReadModelTest {

    private static final List<String> CURATED_TAXONOMY_SORTED = List.of(
            "java-parse.external_targets_unresolved",
            "java.call_receiver_unresolved",
            "java.external_dependency_target",
            "java.parse.call.missing-from-graph",
            "java.parse.call.unmapped-target",
            "java.recall.typed-miss");

    private final LinkResolutionReadModel model = new LinkResolutionReadModel();

    // ===== happy path =====

    @Test
    void happyPathReportsExactCountsRateDenseReasonsAndSparseLinkTypes() {
        IndexingValidationSummary summary = summary("gen-1", 100, 80,
                Map.of("calls", 60, "injects", 10, "writes", 30),
                Map.of("java.external_dependency_target", 9, "java.call_receiver_unresolved", 4));

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.available()).isTrue();
        assertThat(result.unavailableReason()).isNull();
        assertThat(result.generationId()).isEqualTo("gen-1");
        assertThat(result.generatedLinkCount()).isEqualTo(100);
        assertThat(result.graphLinkCount()).isEqualTo(80);
        assertThat(result.droppedLinkCount()).isEqualTo(20);
        assertThat(result.resolutionRate()).isEqualTo("0.800");
        assertThat(result.resolutionRateValue()).isEqualTo(0.8d);
        assertThat(result.droppedReason()).isEqualTo(IndexingValidationSummary.LINK_COUNT_REASON);
        // DENSE: all six curated keys present, sorted, populated exact, the rest explicit 0 (incl. reserved).
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(
                Map.of("java.external_dependency_target", 9, "java.call_receiver_unresolved", 4)));
        // SPARSE: mirror of linkTypeCounts, sorted.
        assertThat(result.byLinkType()).containsExactlyEntriesOf(linkedSorted(
                Map.of("calls", 60, "injects", 10, "writes", 30)));
    }

    @Test
    void positiveZeroDroppedReportsNullDroppedReasonAndUnityRate() {
        IndexingValidationSummary summary = summary("gen-z", 80, 80,
                Map.of("calls", 80), Map.of());

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.available()).isTrue();
        assertThat(result.droppedLinkCount()).isZero();
        assertThat(result.droppedReason()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("1.000");
        assertThat(result.resolutionRateValue()).isEqualTo(1.0d);
    }

    @Test
    void sc003AbsentTestLinkTypeKeyIsNeverFabricatedAsZero() {
        IndexingValidationSummary summary = summary("gen-3", 100, 80,
                Map.of("calls", 60, "injects", 10, "writes", 30), Map.of());

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.byLinkType()).doesNotContainKey("tests");
        assertThat(result.byLinkType()).containsOnlyKeys("calls", "injects", "writes");
    }

    // ===== FR-004 zero-denominator (reconciliation-valid) =====

    @Test
    void zeroDenominatorValidReportsAvailableWithNaSentinelAndDenseZeros() {
        IndexingValidationSummary summary = summary("gen-0", 0, 0, Map.of(), Map.of());

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.available()).isTrue();
        assertThat(result.unavailableReason()).isNull();
        assertThat(result.generatedLinkCount()).isZero();
        assertThat(result.graphLinkCount()).isZero();
        assertThat(result.droppedLinkCount()).isZero();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.resolutionRateValue()).isNull();
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(Map.of()));
        assertThat(result.byLinkType()).isEmpty();
    }

    // ===== FR-005 degraded: legacy-null graph =====

    @Test
    void legacyNullGraphReportsUnavailableButStillSurfacesGeneratedAndDenseMaps() {
        IndexingValidationSummary summary = summary("gen-legacy", 100, null,
                Map.of("calls", 60, "injects", 40),
                Map.of("java.call_receiver_unresolved", 7));

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("legacy-manifest-no-graph-link-count");
        assertThat(result.generationId()).isEqualTo("gen-legacy");
        assertThat(result.generatedLinkCount()).isEqualTo(100); // reported from summary, NOT nulled.
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.resolutionRateValue()).isNull();
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(
                Map.of("java.call_receiver_unresolved", 7)));
        assertThat(result.byLinkType()).containsExactlyEntriesOf(linkedSorted(
                Map.of("calls", 60, "injects", 40)));
    }

    @Test
    void legacyZeroGeneratedWithNullGraphFollowsFr005NotFr004() {
        // generated=0 AND graph=null → degraded wins over the FR-004 zero-denominator available path.
        IndexingValidationSummary summary = summary("gen-lz", 0, null, Map.of(), Map.of());

        LinkResolution result = model.fromSummary(summary);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("legacy-manifest-no-graph-link-count");
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.graphLinkCount()).isNull();
    }

    // ===== FR-005 degraded: lacks-persisted-summary =====

    @Test
    void lacksSummaryReportsManifestSummaryUnavailableWithFullMatrix() {
        // A lacks-persisted-summary manifest maps to a summary with generated=0, empty linkTypeCounts, but
        // graphLinkCount==null. The read-model is given the explicit lacksPersistedSummary flag.
        IndexingValidationSummary summary = summary("gen-lacks", 0, null, Map.of(),
                Map.of("java.external_dependency_target", 1));

        LinkResolution result = model.fromSummary(summary, true);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("manifest-summary-unavailable");
        assertThat(result.generationId()).isEqualTo("gen-lacks");
        assertThat(result.generatedLinkCount()).isZero();
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(
                Map.of("java.external_dependency_target", 1)));
        assertThat(result.byLinkType()).isEmpty();
    }

    @Test
    void precedenceComboLacksSummaryAndNullGraphYieldsManifestSummaryUnavailable() {
        // BOTH lacksPersistedSummary AND graphLinkCount==null hold → the broader cause wins deterministically.
        IndexingValidationSummary summary = summary("gen-combo", 0, null,
                Map.of(), Map.of("java.recall.typed-miss", 3));

        LinkResolution result = model.fromSummary(summary, true);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("manifest-summary-unavailable");
        assertThat(result.generationId()).isEqualTo("gen-combo");
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(
                Map.of("java.recall.typed-miss", 3)));
    }

    // ===== FR-014 defensive invariant violation (raw counts) =====

    @Test
    void defensiveInvariantViolationNoMapsReportsReservedReasonWithoutThrowing() {
        LinkResolution result = model.fromCounts("gen-bad", 80, 100, Map.of(), Map.of());

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("invariant-violation-graph-exceeds-generated");
        assertThat(result.generationId()).isEqualTo("gen-bad");
        assertThat(result.generatedLinkCount()).isEqualTo(80); // reflects the supplied raw generated count.
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a"); // never > "1.000".
        assertThat(result.resolutionRateValue()).isNull();
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).isEmpty();
        assertThat(result.byLinkType()).isEmpty();
    }

    @Test
    void defensiveInvariantViolationWithMapsStillEmitsDenseAndSparseMaps() {
        LinkResolution result = model.fromCounts("gen-bad2", 80, 100,
                Map.of("java.external_dependency_target", 5),
                Map.of("calls", 30, "writes", 50));

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("invariant-violation-graph-exceeds-generated");
        assertThat(result.generatedLinkCount()).isEqualTo(80);
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.droppedReason()).isNull();
        // DENSE when maps were in hand (FR-013/FR-014).
        assertThat(result.reasonCounts()).containsExactlyEntriesOf(orderedReasonCounts(
                Map.of("java.external_dependency_target", 5)));
        assertThat(result.byLinkType()).containsExactlyEntriesOf(linkedSorted(
                Map.of("calls", 30, "writes", 50)));
    }

    // ===== T006 FR-006 not-indexed / corrupt factories =====

    @Test
    void notIndexedFactoryEmitsFr006NullEmptyMatrix() {
        LinkResolution result = LinkResolutionReadModel.notIndexed();

        assertFr006Shape(result, "not-indexed");
    }

    @Test
    void corruptFactoryEmitsFr006NullEmptyMatrix() {
        LinkResolution result = LinkResolutionReadModel.corrupt();

        assertFr006Shape(result, "manifest-corrupt");
    }

    private static void assertFr006Shape(LinkResolution result, String expectedReason) {
        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo(expectedReason);
        assertThat(result.generationId()).isNull();
        assertThat(result.generatedLinkCount()).isNull();
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.resolutionRateValue()).isNull();
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).isEmpty();
        assertThat(result.byLinkType()).isEmpty();
    }

    // ===== taxonomy constant pin =====

    @Test
    void curatedTaxonomyIsExactlyTheSixSourceVerifiedSortedCodes() {
        assertThat(LinkResolutionReadModel.CURATED_RECALL_REASON_CODES)
                .containsExactlyElementsOf(CURATED_TAXONOMY_SORTED);
    }

    // ===== helpers =====

    private static IndexingValidationSummary summary(String generationId, int generated, Integer graph,
            Map<String, Integer> linkTypeCounts, Map<String, Integer> diagnosticCounts) {
        return new IndexingValidationSummary(generationId, generationId, generationId,
                GenerationFreshnessState.CURRENT, 0L, List.of(), 0, Map.of(), generated, graph,
                linkTypeCounts, diagnosticCounts, List.of(), Map.of(), false,
                IndexingValidationSummary.Truncation.none(100), List.of());
    }

    /** Dense curated taxonomy with explicit 0s, sorted, overlaid with the supplied populated counts. */
    private static java.util.LinkedHashMap<String, Integer> orderedReasonCounts(Map<String, Integer> populated) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<>();
        for (String code : CURATED_TAXONOMY_SORTED) {
            m.put(code, populated.getOrDefault(code, 0));
        }
        return m;
    }

    private static java.util.LinkedHashMap<String, Integer> linkedSorted(Map<String, Integer> source) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<>();
        source.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> m.put(e.getKey(), e.getValue()));
        return m;
    }
}
