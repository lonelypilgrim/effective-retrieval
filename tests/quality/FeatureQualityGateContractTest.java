package quality;

import io.effective.retrieval.core.api.model.FeatureQualityReport;
import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import io.effective.retrieval.distribution.DependencyLicenseReportService;
import io.effective.retrieval.distribution.FeatureQualityGate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureQualityGateContractTest {
    @TempDir
    Path tempDir;

    @Test
    void failsWhenExecutableTestLocRatioIsBelowTwoToOne() throws Exception {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                class One {
                    void a() {}
                    void b() {}
                }
                """);
        write("src/test/java/com/acme/OneTest.java", """
                package com.acme;
                class OneTest {
                    void a() {}
                }
                """);

        FeatureQualityReport report = new FeatureQualityGate().evaluate(tempDir, "main",
                List.of(new DependencyLicenseReportService.DeclaredDependency("org.apache.lucene:lucene-core", "compile", "Apache-2.0")));

        assertThat(report.passed()).isFalse();
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(2);
        assertThat(report.testToProductionRatio()).isEqualTo(2.0 / 3.0);
    }

    @Test
    void allowsEnterpriseFriendlyLuceneLicensesAndRejectsUnknownRuntimeLicenses() throws Exception {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                class One {}
                """);
        write("src/test/java/com/acme/OneTest.java", """
                package com.acme;
                class OneTest {
                    void a() {}
                    void b() {}
                    void c() {}
                }
                """);

        FeatureQualityReport allowed = new FeatureQualityGate().evaluate(tempDir, "main", List.of(
                new DependencyLicenseReportService.DeclaredDependency("org.apache.lucene:lucene-core", "compile", "Apache License, Version 2.0"),
                new DependencyLicenseReportService.DeclaredDependency("org.apache.lucene:lucene-analysis-common", "compile", "Apache-2.0"),
                new DependencyLicenseReportService.DeclaredDependency("org.apache.lucene:lucene-queryparser", "compile", "Apache 2.0"),
                new DependencyLicenseReportService.DeclaredDependency("com.fasterxml.jackson.core:jackson-databind", "compile", "Apache-2.0")));
        DependencyLicenseReport rejected = new DependencyLicenseReportService().report(List.of(
                new DependencyLicenseReportService.DeclaredDependency("example:runtime-only", "compile", "UNKNOWN")));

        assertThat(allowed.passed()).isTrue();
        assertThat(allowed.dependencyLicenseReport().dependencies())
                .extracting(record -> record.coordinates() + "#" + record.normalizedLicense() + "#" + record.status())
                .containsExactly(
                        "org.apache.lucene:lucene-core#APACHE-2.0#ALLOWED",
                        "org.apache.lucene:lucene-analysis-common#APACHE-2.0#ALLOWED",
                        "org.apache.lucene:lucene-queryparser#APACHE-2.0#ALLOWED",
                        "com.fasterxml.jackson.core:jackson-databind#APACHE-2.0#ALLOWED");
        assertThat(rejected.passed()).isFalse();
        assertThat(rejected.dependencies().getFirst().status().name()).isEqualTo("REJECTED");
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = tempDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
