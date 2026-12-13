package performance;

import io.effective.retrieval.core.api.model.EnterpriseFixtureCorpus;
import io.effective.retrieval.core.api.model.PerformanceBaselineReport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EnterpriseHardeningPerformanceBaselineTest {
    @Test
    void recordsMediumEnterpriseCorpusBaselineAndPathologicalTraversalThreshold() {
        EnterpriseFixtureCorpus corpus = new EnterpriseFixtureCorpus("synthetic-enterprise-hardening", 5_000, 25_000,
                List.of("Spring XML", "servlet", "Struts", "Hibernate", "JSP/FTL", "MyBatis", "SQL"));
        PerformanceBaselineReport report = new PerformanceBaselineReport(corpus, 12_000, 50,
                512L * 1024L * 1024L, 8, Map.of("java", "21", "os", "local-ci"), true);
        PerformanceBaselineReport pathological = new PerformanceBaselineReport(corpus, 12_000, 50,
                512L * 1024L * 1024L, 128, Map.of("java", "21", "os", "local-ci"), false);

        assertThat(report.corpus().satisfiesPerformanceBaselineSize()).isTrue();
        assertThat(report.regressionThresholdPassed()).isTrue();
        assertThat(pathological.regressionThresholdPassed()).isFalse();
    }
}
