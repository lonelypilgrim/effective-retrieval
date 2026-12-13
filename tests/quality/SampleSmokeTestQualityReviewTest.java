package quality;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SampleSmokeTestQualityReviewTest {
    @Test
    void sampleSmokeTestsUseExactAssertionsAndClearPhases() throws Exception {
        // setup
        Path root = repoRoot();
        List<Path> testFiles = List.of(
                root.resolve("tests/contract/SampleSmokeReportContractTest.java"),
                root.resolve("tests/smoke/SampleEnterpriseWorkflowSmokeTest.java"),
                root.resolve("tests/golden/SampleEnterpriseRouteToTableSmokeTest.java"));

        // action
        String joined = String.join("\n", testFiles.stream().map(SampleSmokeTestQualityReviewTest::read).toList());

        // verification
        assertThat(joined).doesNotContain("assertNotNull", "isNotEmpty()", "isGreaterThan(0)", "isPositive()");
        assertThat(joined).contains("containsExactly", "isEqualTo", "// setup", "// action", "// verification");
        assertThat(joined).contains("sample.dynamic_sql_weak_evidence", "sample.ambiguous_dao_evidence",
                "sample.ui_surface_missing", "sample.required_evidence_missing", "responseSizeBytes");
    }

    @Test
    void sampleSmokeTestsVerifyNoResultRankingAndBoundCases() throws Exception {
        // setup
        Path root = repoRoot();

        // action
        String contractTest = read(root.resolve("tests/contract/SampleSmokeReportContractTest.java"));
        String smokeTest = read(root.resolve("tests/smoke/SampleEnterpriseWorkflowSmokeTest.java"));
        String goldenTest = read(root.resolve("tests/golden/SampleEnterpriseRouteToTableSmokeTest.java"));

        // verification
        assertThat(contractTest).contains("rank", "score", "maxResponseSize", "sample.response_truncated");
        assertThat(smokeTest).contains("missing_sample_coverage", "failed", "weak_evidence", "degraded");
        assertThat(goldenTest).contains("steps.size() <= 3", "containsExactly");
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
