package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeatureQualityReportTest {
    @Test
    void reportsExactTwoToOneLocGatePass() {
        FeatureQualityReport report = new FeatureQualityReport("merge-base..HEAD", "main", 1000, 2000, 2.0,
                true, List.of("README.md"), new DependencyLicenseReport(List.of(), true));

        assertThat(report.productionJavaLoc()).isEqualTo(1000);
        assertThat(report.executableTestLoc()).isEqualTo(2000);
        assertThat(report.testToProductionRatio()).isEqualTo(2.0);
        assertThat(report.excludedPaths()).containsExactly("README.md");
        assertThat(report.passed()).isTrue();
    }

    @Test
    void rejectsPassingReportBelowTwoToOneGate() {
        DependencyLicenseReport licenses = new DependencyLicenseReport(List.of(), true);

        assertThatThrownBy(() -> new FeatureQualityReport("merge-base..HEAD", "main", 1000, 1500, 1.5,
                true, List.of(), licenses))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2:1");
    }
}
