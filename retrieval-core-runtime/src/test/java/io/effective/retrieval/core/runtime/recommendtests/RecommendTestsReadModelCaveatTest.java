package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T027 (US2, FR-012) — every {@code ok} response carries a mandatory non-empty {@code caveat}
 * stating the absence-means-no-link invariant; {@code minimumSafeSet}/{@code minimumSafe} never appear.
 */
class RecommendTestsReadModelCaveatTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private static GraphSnapshot covered() {
        String m = "java.method:org.x.Svc#save(P)";
        return RecommendTestsFixtures.builder()
                .method(m, "save")
                .method("java.method:org.x.SvcTest#t", "t")
                .testMethod("test.junit.method:org.x.SvcTest#t", "t", "api/src/test/java/org/x/SvcTest.java")
                .link("java.method:org.x.SvcTest#t", m, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#t", "java.method:org.x.SvcTest#t",
                        "same_method_as", Confidence.EXACT)
                .build();
    }

    @Test
    void everyOkResponseCarriesTheMandatoryCaveat() {
        RecommendTestsResult r = model.recommend(covered(), List.of("java.method:org.x.Svc#save(P)"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.caveat()).isNotBlank();
        assertThat(r.caveat()).contains("absence").contains("NEVER that no test exists");
        assertThat(r.caveat().toLowerCase()).doesNotContain("minimumsafe");
    }

    @Test
    void allGapsOkResponseStillCarriesTheCaveat() {
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method("java.method:org.x.Bare#m()", "m").build();
        RecommendTestsResult r = model.recommend(g, List.of("java.method:org.x.Bare#m()"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.caveat()).isNotBlank();
    }
}
