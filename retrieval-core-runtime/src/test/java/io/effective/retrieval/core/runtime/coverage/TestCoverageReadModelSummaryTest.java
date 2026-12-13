package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.ContainerCount;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (US1) — integration of the coverageSummary into the read-model path: the summary is computed over
 * the FULL pre-truncation set (total == N, NOT the 100 flat-list cap), with exact distinct/omitted indicators,
 * and it SURVIVES the byte-ceiling rebuild + pageInfo copy (attached late, AC4). Empty subject → no summary.
 */
class TestCoverageReadModelSummaryTest {

    private final TestCoverageReadModel readModel = new TestCoverageReadModel();

    // ----- US1 AC1/AC2: full-count BEFORE the cap (total != 100) -----

    @Test
    void coverageSummaryReflectsFullPreCapSetWithExactContainerDistribution() {
        // A java.class covered_by 120 tests across 3 test-class containers: ContainerA(60), ContainerB(40),
        // ContainerC(20). The flat entries list caps at 100, but the summary must report total=120.
        CoverageFixtures.Builder b = CoverageFixtures.builder()
                .add("java.class:com.acme.Subject", "java.class", "Subject")
                .add("java.method:com.acme.Subject#run()", "java.method", "run")
                .declares("java.class:com.acme.Subject", "java.method:com.acme.Subject#run()");
        addCoveringTests(b, "com.acme.ContainerA", 60);
        addCoveringTests(b, "com.acme.ContainerB", 40);
        addCoveringTests(b, "com.acme.ContainerC", 20);
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        TestCoverageView view = readModel.coverage(snapshot, "java.class:com.acme.Subject");

        // flat list is capped at 100, but the summary sees the FULL 120.
        assertThat(view.entries()).hasSize(100);
        assertThat(view.truncated()).isTrue();
        assertThat(view.coverageSummary()).isNotNull();
        assertThat(view.coverageSummary().total()).isEqualTo(120);
        assertThat(view.coverageSummary().distinctContainerCount()).isEqualTo(3);
        assertThat(view.coverageSummary().byContainerOmittedCount()).isZero();
        assertThat(view.coverageSummary().byContainer()).containsExactly(
                new ContainerCount("com.acme.ContainerA", 60),
                new ContainerCount("com.acme.ContainerB", 40),
                new ContainerCount("com.acme.ContainerC", 20));
        assertThat(view.coverageSummary().topEntries()).hasSize(10);
    }

    // ----- US1 AC4: byte-ceiling survival -----

    @Test
    void coverageSummarySurvivesByteCeilingRebuildAndReflectsFullSet() {
        // Pathologically long ids force enforceResponseSize to trim the flat list well below 100, but the
        // late-attached summary must SURVIVE and still report the FULL pre-cap distribution.
        String pad = "x".repeat(6000);
        CoverageFixtures.Builder b = CoverageFixtures.builder()
                .add("java.class:com.acme.Subject", "java.class", "Subject")
                .add("java.method:com.acme.Subject#run()", "java.method", "run")
                .declares("java.class:com.acme.Subject", "java.method:com.acme.Subject#run()");
        for (int i = 0; i < 80; i++) {
            String testId = "test.junit.method:com.acme.HugeTest" + pad + "#t" + i;
            b.add(testId, "test.junit.method", "t" + i)
                    .calls(testId, "java.method:com.acme.Subject#run()", Confidence.EXACT);
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        TestCoverageView view = readModel.coverage(snapshot, "java.class:com.acme.Subject");

        // the byte ceiling trimmed the flat list below the full count...
        assertThat(view.truncated()).isTrue();
        assertThat(view.entries().size()).isLessThan(80);
        // ...but the late-attached summary survived and reflects the FULL 80-entry set.
        assertThat(view.coverageSummary()).isNotNull();
        assertThat(view.coverageSummary().total()).isEqualTo(80);
        assertThat(view.coverageSummary().distinctContainerCount()).isEqualTo(1);
        assertThat(view.coverageSummary().byContainer()).containsExactly(
                new ContainerCount("com.acme.HugeTest" + pad, 80));
    }

    // ----- US1 AC3: empty subject → no summary -----

    @Test
    void emptyCoverageLeavesSummaryNull() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.class:com.acme.Lonely", "java.class", "Lonely")
                .buildNoUnboundedScan();

        TestCoverageView view = readModel.coverage(snapshot, "java.class:com.acme.Lonely");

        assertThat(view.entries()).isEmpty();
        assertThat(view.coverageSummary()).isNull();
    }

    private static void addCoveringTests(CoverageFixtures.Builder b, String container, int count) {
        for (int i = 0; i < count; i++) {
            String testId = "test.junit.method:" + container + "#t" + String.format("%03d", i);
            b.add(testId, "test.junit.method", "t" + i)
                    .calls(testId, "java.method:com.acme.Subject#run()", Confidence.EXACT);
        }
    }
}
