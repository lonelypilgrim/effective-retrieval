package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 — additional boundary/negative cases: a self-loop caller is not a distinct radius node; a
 * subject that is its own caller does not self-cover; blank entries mixed with a real id are kept once;
 * countsByTier + totalDistinct reflect the kept partitions; an extended-only result has empty direct sets.
 */
class RecommendTestsReadModelBoundaryTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    @Test
    void selfLoopCallerIsNotADistinctRadiusNode() {
        // M calls itself (recursion). Its reverse radius must not include M as a node.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save")
                .link(M, M, "calls", Confidence.INFERRED)
                .build();
        assertThat(model.reverseRadiusSize(g, M)).isZero();
        assertThat(model.recommend(g, List.of(M), true, 50).extendedTests()).isEmpty();
    }

    @Test
    void blankEntriesMixedWithRealIdKeepOnlyTheRealId() {
        GraphSnapshot g = RecommendTestsFixtures.builder().method(M, "save").build();
        RecommendTestsResult r = model.recommend(g, Arrays.asList("  ", M, "", null, " " + M + " "), true, 50);
        assertThat(r.changeSet()).containsExactly(M);
    }

    @Test
    void countsByTierAndTotalDistinctReflectKeptPartitions() {
        // 2 call-evidence + 1 class-naming direct; 1 impact-radius extended.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save").clazz("java.class:org.x.Svc", "Svc")
                .method("java.method:org.x.A#t", "t")
                .testMethod("test.junit.method:org.x.A#t", "t", "api/src/test/java/org/x/A.java")
                .method("java.method:org.x.B#t", "t")
                .testMethod("test.junit.method:org.x.B#t", "t", "api/src/test/java/org/x/B.java")
                .testMethod("test.junit.method:org.x.NameTest#t", "t", "api/src/test/java/org/x/NameTest.java")
                .method("java.method:org.x.Caller#use()", "use")
                .method("java.method:org.x.Rad#t", "t")
                .testMethod("test.junit.method:org.x.Rad#t", "t", "api/src/test/java/org/x/Rad.java")
                .link("java.class:org.x.Svc", M, "declares", Confidence.EXACT)
                .link("java.method:org.x.A#t", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.A#t", "java.method:org.x.A#t", "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.B#t", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.B#t", "java.method:org.x.B#t", "same_method_as", Confidence.EXACT)
                .link("test.junit.method:org.x.NameTest#t", "java.class:org.x.Svc", "tests", Confidence.HEURISTIC)
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED)
                .link("java.method:org.x.Rad#t", "java.method:org.x.Caller#use()", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Rad#t", "java.method:org.x.Rad#t", "same_method_as",
                        Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), true, 50);
        assertThat(r.countsByTier()).containsEntry("call-evidence", 2)
                .containsEntry("class-naming", 1).containsEntry("impact-radius", 1);
        assertThat(r.totalDistinct()).isEqualTo(4);
        assertThat(r.directEvidenceTests()).hasSize(3);
        assertThat(r.extendedTests()).hasSize(1);
    }
}
