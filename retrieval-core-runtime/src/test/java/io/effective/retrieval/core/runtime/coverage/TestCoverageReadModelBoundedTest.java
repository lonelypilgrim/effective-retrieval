package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

/** Feature 113 — TQ-002: per-subject cap, truncation metadata, follow-up handle, no unbounded scan. */
class TestCoverageReadModelBoundedTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();
    private static final String METHOD = "java.method:com.example.Hub#busy()";

    private static String testId(int i) {
        return String.format("test.junit.method:com.example.HubTest#t%04d", i);
    }

    @Test
    void cappedWithTruncationMetadataAndFollowupHandle() {
        CoverageFixtures.Builder b = CoverageFixtures.builder().add(METHOD, "java.method", "busy");
        int total = TestCoverageReadModel.MAX_COVERAGE_ENTRIES + 25;
        for (int i = 0; i < total; i++) {
            b.add(testId(i), "test.junit.method", "t" + i).calls(testId(i), METHOD, Confidence.INFERRED);
        }
        GraphSnapshot snap = b.buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, METHOD);

        assertThat(view.entries()).hasSize(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(view.truncated()).isTrue();
        assertThat(view.omittedCount()).isEqualTo(25);
        assertThat(view.followupHandle()).isNotNull().startsWith(METHOD + "@after=");
        // notes reflect the CAPPED entries (bounded answer), still all call-evidence
        assertThat(view.notes().callEvidenceCount()).isEqualTo(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
    }

    @Test
    void notTruncatedWhenWithinCap() {
        CoverageFixtures.Builder b = CoverageFixtures.builder().add(METHOD, "java.method", "busy");
        for (int i = 0; i < 5; i++) {
            b.add(testId(i), "test.junit.method", "t" + i).calls(testId(i), METHOD, Confidence.INFERRED);
        }
        TestCoverageView view = model.coverage(b.buildNoUnboundedScan(), METHOD);

        assertThat(view.entries()).hasSize(5);
        assertThat(view.truncated()).isFalse();
        assertThat(view.omittedCount()).isZero();
        assertThat(view.followupHandle()).isNull();
    }

    @Test
    void neverCallsLinksUnboundedScan() {
        // The NoUnboundedScanSnapshot decorator throws on linksUnboundedScan; reaching here proves it unused.
        CoverageFixtures.Builder b = CoverageFixtures.builder().add(METHOD, "java.method", "busy");
        for (int i = 0; i < 10; i++) {
            b.add(testId(i), "test.junit.method", "t" + i).calls(testId(i), METHOD, Confidence.EXACT);
        }
        TestCoverageView view = model.coverage(b.buildNoUnboundedScan(), METHOD);
        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
    }
}
