package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T014, T015 / FR-001, FR-002, FR-008): the unified {@link PageInfo} envelope on
 * {@code get_test_coverage}. Coverage is a COUNT-CAP tool — the {@code @after} follow-up reaches every
 * dropped entry, so {@code omittedCount = total − returned} (nothing reachable is skipped) and it pages
 * via the follow-up handle, NOT a cursor (cursor stays null even when hasMore). CONCISE is a NO-OP.
 */
class CoveragePageInfoShapeTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();
    private static final String METHOD = "java.method:com.example.Hub#busy()";

    private static String testId(int i) {
        return String.format("test.junit.method:com.example.HubTest#t%04d", i);
    }

    private static GraphSnapshot snapshotWithCovering(int count) {
        CoverageFixtures.Builder b = CoverageFixtures.builder().add(METHOD, "java.method", "busy");
        for (int i = 0; i < count; i++) {
            b.add(testId(i), "test.junit.method", "t" + i).calls(testId(i), METHOD, Confidence.INFERRED);
        }
        return b.buildNoUnboundedScan();
    }

    @Test
    void withinCapReportsExactTotalReturnedNoMoreAndNullCursor() {
        TestCoverageView view = model.coverage(snapshotWithCovering(5), METHOD);

        PageInfo info = view.pageInfo();
        assertThat(info).isNotNull();
        assertThat(info.total()).isEqualTo(5);
        assertThat(info.returned()).isEqualTo(5);
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull(); // follow-up-handle tool, not a cursor tool
        assertThat(info.byteEstimate()).isEqualTo(ResponseEstimator.coverageBytes(view.entries()));
        assertThat(info.tokenEstimate()).isEqualTo(ResponseEstimator.tokens(info.byteEstimate()));
    }

    @Test
    void overCapReportsOmittedCountAsTotalMinusReturnedWithHasMoreAndNullCursor() {
        int over = TestCoverageReadModel.MAX_COVERAGE_ENTRIES + 25;
        TestCoverageView view = model.coverage(snapshotWithCovering(over), METHOD);

        PageInfo info = view.pageInfo();
        assertThat(info.total()).isEqualTo(over);
        assertThat(info.returned()).isEqualTo(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(info.hasMore()).isTrue();
        // omittedCount = total − returned (the @after follow-up reaches every dropped entry; no skip).
        assertThat(info.omittedCount()).isEqualTo(25);
        assertThat(info.omittedCount()).isEqualTo(info.total() - info.returned());
        assertThat(info.cursor()).isNull();
        // the follow-up handle (NOT a cursor) carries the resume token.
        assertThat(view.followupHandle()).isNotNull().startsWith(METHOD + "@after=");
    }

    @Test
    void emptyCoverageIsAWellFormedZeroEnvelope() {
        // a method nothing covers ⇒ 0 entries.
        TestCoverageView view = model.coverage(snapshotWithCovering(0), METHOD);

        PageInfo info = view.pageInfo();
        assertThat(info.total()).isZero();
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(info.byteEstimate()).isEqualTo(2);
    }

    @Test
    void notIndexedViewStillCarriesAWellFormedPageInfo() {
        TestCoverageView view = model.coverage(snapshotWithCovering(3), "java.method:does.not.Exist#x()");

        // a subject not present resolves to OK-empty (no entries) — still a well-formed envelope.
        assertThat(view.pageInfo()).isNotNull();
        assertThat(view.pageInfo().total()).isEqualTo(view.entries().size() + view.omittedCount());
    }
}
