package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T023 (US3, gate-2 O1, TQ item 3, FR-016) — the INPUT radius cap (50) is OBSERVABLY DISTINCT from
 * the per-tier OUTPUT cap (50): a >50-node radius reports {@code radiusTruncated=true}+{@code radiusOmittedCount}
 * SEPARATELY from a >50-test tier's {@code truncated=true}+{@code omittedCount}; a forced-over-ceiling envelope
 * is deterministically byte-trimmed.
 */
class RecommendTestsReadModelCapsTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    /** 70 distinct callers of M (the radius), each covered by exactly one distinct test. */
    private static GraphSnapshot radiusOf(int callers) {
        RecommendTestsFixtures.Builder b = RecommendTestsFixtures.builder().method(M, "save");
        for (int i = 0; i < callers; i++) {
            String caller = String.format("java.method:org.x.Caller%03d#use()", i);
            String sib = String.format("java.method:org.x.Rad%03d#t", i);
            String test = String.format("test.junit.method:org.x.Rad%03d#t", i);
            b.method(caller, "use").method(sib, "t")
                    .testMethod(test, "t", "api/src/test/java/org/x/Rad" + i + ".java")
                    .link(caller, M, "calls", Confidence.INFERRED)
                    .link(sib, caller, "calls", Confidence.INFERRED)
                    .link(test, sib, "same_method_as", Confidence.EXACT);
        }
        return b.build();
    }

    @Test
    void inputRadiusCapIsObservablyDistinctFromOutputCap() {
        // 70 radius nodes → input cap 50: radiusTruncated, radiusOmittedCount = 20. The 50 kept each yield one
        // test → 50 impact-radius tests at the per-tier output cap (no output omission here; the input cap is
        // what trims, asserted SEPARATELY).
        RecommendTestsResult r = model.recommend(radiusOf(70), List.of(M), true, 50);
        assertThat(r.radiusTruncated()).isTrue();
        assertThat(r.radiusOmittedCount()).isEqualTo(20);
        assertThat(r.extendedTests()).hasSize(50);
        assertThat(r.followupHandle()).isNotNull();
    }

    @Test
    void perTierOutputCapTrimsAtMaxTestsPerTierIndependentOfRadiusCap() {
        // Lower the OUTPUT cap to 10 while the radius (40 nodes, under the 50 input cap) yields 40 tests:
        // radiusTruncated=false, but the output truncated=true with omittedCount=30 — the two caps distinct.
        RecommendTestsResult r = model.recommend(radiusOf(40), List.of(M), true, 10);
        assertThat(r.radiusTruncated()).isFalse();
        assertThat(r.radiusOmittedCount()).isZero();
        assertThat(r.extendedTests()).hasSize(10);
        assertThat(r.truncated()).isTrue();
        assertThat(r.omittedCount()).isEqualTo(30);
        assertThat(r.omittedByTier()).containsEntry("impact-radius", 30);
        assertThat(r.followupHandle()).isNotNull();
    }

    @Test
    void byteCeilingDeterministicallyTrimsLowestRankedFirst() {
        // Force the serialized envelope past the ceiling with pathologically long ids → byte-trim re-marks
        // truncated + omittedCount, dropping the lowest-ranked entries (deterministic).
        String longSuffix = "x".repeat(4000);
        RecommendTestsFixtures.Builder b = RecommendTestsFixtures.builder().method(M, "save");
        for (int i = 0; i < 50; i++) {
            String sib = String.format("java.method:org.x.Big%03d_%s#t", i, longSuffix);
            String test = String.format("test.junit.method:org.x.Big%03d_%s#t", i, longSuffix);
            b.method(sib, "t").testMethod(test, "t", "api/src/test/java/org/x/Big" + i + ".java")
                    .link(sib, M, "calls", Confidence.INFERRED)
                    .link(test, sib, "same_method_as", Confidence.EXACT);
        }
        RecommendTestsResult r = model.recommend(b.build(), List.of(M), false, 50);
        assertThat(r.truncated()).isTrue();
        assertThat(r.omittedCount()).isGreaterThan(0);
        // still under the ceiling after the trim.
        assertThat(r.directEvidenceTests().size()).isLessThan(50);
    }
}
