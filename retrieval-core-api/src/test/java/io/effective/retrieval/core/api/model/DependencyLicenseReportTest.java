package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DependencyLicenseReportTest {
    @Test
    void capturesRejectedCompileDependencyAndJUnitTestException() {
        ArtifactLinkEvidenceRecord evidence = evidence("pom.xml", 12);
        DependencyLicenseRecord rejected = new DependencyLicenseRecord("bad:lib:1.0", "compile",
                "GPL-3.0", "GPL-3.0", DependencyLicenseStatus.REJECTED, List.of(evidence));
        DependencyLicenseRecord junit = new DependencyLicenseRecord("org.junit.jupiter:junit-jupiter:5.11.4", "test",
                "JUnit", "JUnit", DependencyLicenseStatus.TEST_SCOPE_EXCEPTION, List.of(evidence));
        DependencyLicenseReport report = new DependencyLicenseReport(List.of(rejected, junit), false);

        assertThat(report.dependencies()).extracting(DependencyLicenseRecord::status)
                .containsExactly(DependencyLicenseStatus.REJECTED, DependencyLicenseStatus.TEST_SCOPE_EXCEPTION);
        assertThat(report.passed()).isFalse();
    }

    @Test
    void rejectsTestScopeExceptionOutsideTestScope() {
        assertThatThrownBy(() -> new DependencyLicenseRecord("org.junit:junit:4", "runtime",
                "JUnit", "JUnit", DependencyLicenseStatus.TEST_SCOPE_EXCEPTION, List.of(evidence("pom.xml", 8))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("test scope");
    }

    private ArtifactLinkEvidenceRecord evidence(String path, int line) {
        return new ArtifactLinkEvidenceRecord("license-audit", path, line, line, EvidencePrecision.EXACT_LINE,
                Confidence.EXACT, "dependency declaration", List.of());
    }
}
