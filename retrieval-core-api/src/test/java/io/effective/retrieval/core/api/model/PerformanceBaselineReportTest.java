package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PerformanceBaselineReportTest {
    @Test
    void capturesCorpusSizeLatencyMemoryAndEnvironment() {
        EnterpriseFixtureCorpus corpus = new EnterpriseFixtureCorpus("enterprise-hardening", 5_000, 25_000,
                List.of("Spring XML", "servlet", "Struts", "Hibernate", "JSP/FTL", "MyBatis", "SQL"));
        PerformanceBaselineReport report = new PerformanceBaselineReport(corpus, 12_000, 45,
                256_000_000, 8, Map.of("java", "21"), true);

        assertThat(report.corpus().satisfiesPerformanceBaselineSize()).isTrue();
        assertThat(report.queryLatencyMillis()).isEqualTo(45);
        assertThat(report.executionEnvironment()).containsEntry("java", "21");
    }

    @Test
    void rejectsInvalidTraversalDepth() {
        EnterpriseFixtureCorpus corpus = new EnterpriseFixtureCorpus("tiny", 1, 1, List.of());

        assertThatThrownBy(() -> new PerformanceBaselineReport(corpus, 1, 1, 1, 0, Map.of(), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("depth");
    }
}
