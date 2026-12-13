package io.effective.retrieval.core.runtime.recommendtests;

import static io.effective.retrieval.core.runtime.recommendtests.RecommendationPackerFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecommendationRefusalTest {
    @Test
    void firstIndivisibleRowCannotBeSkippedForASmallerLaterRow() {
        var input = source(List.of(row("test:first", Tier.CALL_EVIDENCE, "x".repeat(20000)),
                row("test:second", Tier.CALL_EVIDENCE, "Tests.java")));
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(input);
        assertRefused(result, "first_test_too_large", 2, 4096);
        assertThat(result.delivery().knownCountsByTier()).isEqualTo(Map.of("call-evidence", 2));
        assertThat(result.delivery().omittedFields()).contains("directEvidenceTests", "coverageGaps");
        assertThat(all(input)).hasSize(2);
    }

    @Test
    void genuinelyZeroMaterializationIsSuccessOnlyWhenItsEntireContextFits() {
        var empty = source(List.of());
        assertThat(new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(empty)).isSameAs(empty);
        var large = new RecommendTestsResult("ok", null, List.of("x".repeat(10000)), List.of(), List.of(), empty.coverageGaps(),
                Map.of(), 0, Map.of(), false, 0, false, 0, null, empty.caveat(), "artifact-gen", "graph-gen");
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(large);
        assertRefused(result, "envelope_too_large", 0, 4096);
        assertThat(result.delivery().coverageGapCount()).isEqualTo(1);
        assertThat(result.changeSet()).isEmpty();
        assertThat(result.delivery().omittedFields()).contains("changeSet", "coverageGaps");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 15})
    void failuresDuringFullContextIdentityAndCandidateMeasurementNeverBlessThePayload(int failAt) {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) rows.add(row("test:" + i, Tier.CALL_EVIDENCE, i + "x".repeat(3000)));
        var input = source(rows); AtomicInteger calls = new AtomicInteger();
        var packer = new RecommendationResponsePacker(4096, (payload, bound) -> {
            if (calls.incrementAndGet() == failAt) throw new IOException("injected failure");
            return CompactJsonSizer.measure(payload, bound);
        });
        var result = packer.pack(input);
        assertRefused(result, "measurement_failed", 12, 4096);
        assertThat(calls.get()).isEqualTo(failAt);
        assertThat(result.changeSet()).isEmpty();
        assertThat(result.artifactGenerationId()).isNull(); assertThat(result.graphGenerationId()).isNull();
        assertThat(result.delivery().omittedFields()).contains("changeSet", "artifactGenerationId", "graphGenerationId");
    }

    @Test
    void realSerializationFailureInDiagnosticDetailsReturnsTheFixedCarrier() {
        Diagnostic bad = new Diagnostic("fixture.recall_incomplete", DiagnosticSeverity.WARN, "Known incomplete evidence",
                List.of("target"), null, List.of(), "Inspect", "generation", "fixture", Map.of("unsupported", new Object()));
        var input = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "Tests.java"))).withRecallDiagnostics(List.of(bad));
        var result = new RecommendationResponsePacker().pack(input);
        assertRefused(result, "measurement_failed", 1, 4096);
        assertThat(result.delivery().recallDiagnosticCount()).isEqualTo(1);
        assertThat(result.delivery().omittedFields()).contains("recallDiagnostics");
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "blank", "null"})
    void invalidIdentityPreconditionsNeverCreateInventedDistinctCounts(String condition) {
        var first = row("test:one", Tier.CALL_EVIDENCE, "Tests.java");
        String id = condition.equals("duplicate") ? "test:one" : condition.equals("blank") ? " " : null;
        var input = source(List.of(first, row(id, Tier.CALL_EVIDENCE, "Tests.java")));
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(input);
        assertThat(result.delivery().reason()).isEqualTo("inconsistent_result");
        assertThat(result.delivery().materializedTests()).isNull();
        assertThat(result.delivery().byteOmittedCount()).isNull();
        assertThat(result.delivery().knownCountsByTier()).isEmpty();
        assertThat(result.delivery().omittedFields()).contains("materializedTests", "byteOmittedCount", "knownCountsByTier");
        assertThat(result.delivery().returnedTests()).isZero();
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(4096);
    }

    @Test
    void overflowKeepsSeparatelyValidKnowledgeWithoutAWrappedTotal() {
        var base = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "Tests.java")));
        PackingEvidence cap = PackingEvidence.builder("none").truncated(true).kept(1).dropped(Integer.MAX_VALUE)
                .addDropped("cap:known", 1).build();
        var input = new RecommendTestsResult("ok", null, base.changeSet(), base.directEvidenceTests(), List.of(), base.coverageGaps(),
                base.countsByTier(), 1, Map.of("call-evidence", Integer.MAX_VALUE), true, Integer.MAX_VALUE,
                true, Integer.MAX_VALUE, "after=test:one", base.caveat(), "artifact-gen", "graph-gen", cap, List.of());
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(input);
        assertRefused(result, "inconsistent_result", 1, 4096);
        assertThat(result.delivery().capOmittedCount()).isEqualTo(Integer.MAX_VALUE);
        assertThat(result.radiusOmittedCount()).isEqualTo(Integer.MAX_VALUE);
        assertThat(RecommendationPayload.toPayload(result)).doesNotContainKeys("omittedCount", "totalDistinct");
    }

    @Test
    void malformedCapKnowledgeIsAbsentAndDisclosedInsteadOfZero() {
        var base = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "Tests.java")));
        var input = new RecommendTestsResult("ok", null, base.changeSet(), base.directEvidenceTests(), List.of(), base.coverageGaps(),
                base.countsByTier(), 1, Map.of("call-evidence", -1), true, -1, false, 0, null,
                base.caveat(), "artifact-gen", "graph-gen");
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(input);
        assertRefused(result, "inconsistent_result", 1, 4096);
        assertThat(result.delivery().capOmittedCount()).isNull();
        assertThat(result.delivery().omittedFields()).contains("capOmittedCount");
    }

    @Test
    void optionalMetadataIsRetainedOnlyWholeWhenTheFinalCarrierFits() {
        var base = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "x".repeat(10000))));
        String generation = "g".repeat(10000);
        var input = new RecommendTestsResult("ok", null, List.of("target", "second"), base.directEvidenceTests(), List.of(),
                base.coverageGaps(), base.countsByTier(), 1, Map.of(), false, 0, false, 0, null,
                base.caveat(), generation, "short-graph");
        var result = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(input);
        assertRefused(result, "envelope_too_large", 1, 4096);
        assertThat(result.changeSet()).containsExactly("target", "second");
        assertThat(result.artifactGenerationId()).isNull(); assertThat(result.graphGenerationId()).isEqualTo("short-graph");
        assertThat(result.delivery().omittedFields()).contains("artifactGenerationId").doesNotContain("changeSet", "graphGenerationId");
    }

    @Test
    void copyHelpersPreserveTypedKnowledgeAndLegacyConstructorsDefaultItAbsent() {
        var base = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "x".repeat(10000))));
        var refused = new RecommendationResponsePacker(4096, CompactJsonSizer::measure).pack(base);
        assertThat(base.delivery()).isNull();
        assertThat(refused.withRecallDiagnostics(List.of()).delivery()).isEqualTo(refused.delivery());
        assertThat(refused.withPackingEvidence(null).delivery()).isEqualTo(refused.delivery());
        assertThat(refused.ok()).isFalse();
        assertThat(refused.directEvidenceTests()).isEmpty();
        assertThat(RecommendationPayload.toPayload(refused)).doesNotContainKeys("directEvidenceTests", "extendedTests", "coverageGaps",
                "countsByTier", "totalDistinct", "followupHandle");
    }

    @Test
    void fixedFallbackIndependentlyFitsMinimumBudgetAtMaximumCounterWidths() {
        int maximum = Integer.MAX_VALUE;
        var delivery = new RecommendTestsResult.Delivery("measurement_failed", maximum, 0, maximum, maximum,
                Map.of("call-evidence", maximum - 2, "class-naming", 1, "impact-radius", 1), maximum, maximum,
                List.of("directEvidenceTests", "extendedTests", "coverageGaps", "recallDiagnostics", "packingEvidence",
                        "changeSet", "artifactGenerationId", "graphGenerationId"));
        var carrier = new RecommendTestsResult("recommend_tests.delivery_refused", RecommendationResponsePacker.ADVICE,
                List.of(), List.of(), List.of(), List.of(), Map.of(), 0, Map.of(), false, 0, true, maximum, null,
                RecommendTestsResult.CAVEAT, null, null, null, List.of(), delivery);
        assertThat(bytes(RecommendationPayload.toPayload(carrier))).isLessThanOrEqualTo(4096);
        assertThat(carrier.delivery().materializedTests()).isEqualTo(maximum);
        assertThat(carrier.delivery().byteOmittedCount()).isEqualTo(maximum);
        assertThat(carrier.delivery().capOmittedCount()).isEqualTo(maximum);
        assertThat(carrier.delivery().coverageGapCount()).isEqualTo(maximum);
        assertThat(carrier.delivery().recallDiagnosticCount()).isEqualTo(maximum);
        assertThat(RecommendationPayload.toPayload(carrier)).doesNotContainKeys("totalDistinct", "omittedCount");
    }

    private static void assertRefused(RecommendTestsResult result, String reason, int known, int bound) {
        assertThat(result.status()).isEqualTo("recommend_tests.delivery_refused");
        assertThat(result.ok()).isFalse(); assertThat(result.caveat()).isEqualTo(RecommendTestsResult.CAVEAT);
        assertThat(result.delivery().reason()).isEqualTo(reason);
        assertThat(result.delivery().materializedTests()).isEqualTo(known);
        assertThat(result.delivery().returnedTests()).isZero(); assertThat(result.delivery().byteOmittedCount()).isEqualTo(known);
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(bound);
        assertThat(RecommendationPayload.toPayload(result)).doesNotContainKeys("directEvidenceTests", "extendedTests", "coverageGaps",
                "countsByTier", "totalDistinct", "followupHandle");
    }
}
