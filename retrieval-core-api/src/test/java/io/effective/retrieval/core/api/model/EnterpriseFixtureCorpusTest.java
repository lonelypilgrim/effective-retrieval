package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EnterpriseFixtureCorpusTest {
    @Test
    void recognizesPerformanceSizedEnterpriseCorpus() {
        EnterpriseFixtureCorpus corpus = new EnterpriseFixtureCorpus("enterprise-hardening", 5_000, 25_000,
                List.of("Spring XML", "servlet", "Struts", "Hibernate", "JSP/FTL", "MyBatis", "SQL"));

        assertThat(corpus.satisfiesPerformanceBaselineSize()).isTrue();
        assertThat(corpus.technologyAreas()).hasSize(7);
    }
}
