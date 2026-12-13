package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.DependencyLicenseStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DependencyLicenseReportServiceTest {
    @Test
    void reportsCompileRuntimeProvidedAndTestScopePolicyWithJUnitException() {
        DependencyLicenseReportService service = new DependencyLicenseReportService();

        var report = service.report(List.of(
                new DependencyLicenseReportService.DeclaredDependency("com.fasterxml.jackson.core:jackson-databind", "compile", "Apache License, Version 2.0"),
                new DependencyLicenseReportService.DeclaredDependency("info.picocli:picocli", "runtime", "Apache-2.0"),
                new DependencyLicenseReportService.DeclaredDependency("com.acme:container-api", "provided", "MIT License"),
                new DependencyLicenseReportService.DeclaredDependency("org.junit.jupiter:junit-jupiter", "test", "JUnit"),
                new DependencyLicenseReportService.DeclaredDependency("com.bad:bad-lib", "runtime", "GPL-3.0")));

        assertThat(report.passed()).isFalse();
        assertThat(report.dependencies()).extracting(record -> record.scope() + ":" + record.status())
                .containsExactly(
                        "compile:" + DependencyLicenseStatus.ALLOWED,
                        "runtime:" + DependencyLicenseStatus.ALLOWED,
                        "provided:" + DependencyLicenseStatus.ALLOWED,
                        "test:" + DependencyLicenseStatus.TEST_SCOPE_EXCEPTION,
                        "runtime:" + DependencyLicenseStatus.REJECTED);
    }
}
