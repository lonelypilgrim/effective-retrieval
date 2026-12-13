package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T021 (US3, gate-2 I1, FR-007) — the NEW bounded 1-hop type-filtered reverse helper counts ONLY
 * inbound {@code calls}/{@code configured_as}/{@code injects}, EXCLUDES
 * {@code declares}/{@code tests}/{@code same_method_as}/{@code configures}; a {@code spring.bean} in the radius
 * is walked then yields 0 impact-radius tests (inert-by-design).
 */
class RecommendTestsReadModelReverseHelperTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    @Test
    void reverseRadiusCountsOnlyCallsConfiguredAsInjects() {
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save").clazz("java.class:org.x.Svc", "Svc")
                .method("java.method:org.x.Caller#use()", "use")          // calls → included
                .artifact("spring.bean:svc", "spring.bean", "svc", "ctx.xml")  // configured_as → included
                .artifact("spring.bean:dep", "spring.bean", "dep", "ctx.xml")  // injects → included
                .method("java.method:org.x.Other#m()", "m")              // declares → EXCLUDED
                .artifact("test.junit.method:org.x.T#t", "test.junit.method", "t", "T.java") // tests → EXCLUDED
                .artifact("config.property:p", "config.property", "p", "app.props") // configures → EXCLUDED
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED)
                .link("spring.bean:svc", M, "configured_as", Confidence.EXACT)
                .link("spring.bean:dep", M, "injects", Confidence.EXACT)
                .link("java.class:org.x.Svc", M, "declares", Confidence.EXACT)
                .link("test.junit.method:org.x.T#t", M, "tests", Confidence.HEURISTIC)
                .link("config.property:p", M, "configures", Confidence.INFERRED)
                .build();
        List<RecommendTestsReadModel.RadiusNode> radius = model.reverseRadius(g, M);
        assertThat(radius).extracting(RecommendTestsReadModel.RadiusNode::id)
                .containsExactlyInAnyOrder("java.method:org.x.Caller#use()", "spring.bean:svc",
                        "spring.bean:dep");
        // declares/tests/configures sources MUST NOT be in the radius.
        assertThat(radius).extracting(RecommendTestsReadModel.RadiusNode::id)
                .doesNotContain("java.class:org.x.Svc", "test.junit.method:org.x.T#t", "config.property:p");
    }

    @Test
    void springBeanInRadiusYieldsZeroImpactRadiusTests() {
        // A spring.bean caller is walked (coverage(spring.bean) → not-coverable kind → no tests) → 0 impact.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save")
                .artifact("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .link("spring.bean:svc", M, "configured_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), true, 50);
        assertThat(r.extendedTests()).isEmpty();
        // and the subject itself is a no-test-link gap (no direct test, the inert radius yields nothing).
        assertThat(r.coverageGaps()).extracting(CoverageGap::reason).containsExactly("no-test-link");
    }
}
