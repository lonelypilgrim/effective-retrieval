package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T030 (US5, TQ item 9, FR-010, gate-3 O5) — run-hint derivation: {@code module} is the relative
 * module PATH from the {@code /src/}-split of the test's {@code sourceLocation} (NEVER the artifact
 * {@code module} field, which is {@code "root"}); a null-{@code /src/} test OMITS {@code command} while still
 * emitting {@code selector}+{@code sourcePath}.
 */
class RecommendTestsReadModelRunHintTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private RecommendedTest hintFor(String testSourceLocation) {
        String m = "java.method:org.x.Svc#save(P)";
        String sib = "java.method:org.x.SvcTest#t";
        String test = "test.junit.method:org.x.SvcTest#t";
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(m, "save").method(sib, "t")
                .testMethod(test, "t", testSourceLocation)
                .link(sib, m, "calls", Confidence.INFERRED)
                .link(test, sib, "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(m), false, 50);
        return r.directEvidenceTests().get(0);
    }

    @Test
    void modulesDerivedFromSrcSplitAcrossLayouts() {
        assertThat(hintFor("api/src/test/java/org/x/SvcTest.java").module()).isEqualTo("api");
        assertThat(hintFor("web/src/test/java/org/x/SvcTest.java").module()).isEqualTo("web");
        assertThat(hintFor("liquibase/src/test/java/org/x/SvcTest.java").module()).isEqualTo("liquibase");
        assertThat(hintFor("test-suite/module/api/src/test/java/org/x/SvcTest.java").module())
                .isEqualTo("test-suite/module/api");
    }

    @Test
    void moduleIsNeverTheArtifactModuleFieldRoot() {
        // The fixture sets the artifact module to "root" (the InMemory default), but the sourceLocation is
        // api/src/... → module must be "api", proving the artifact module field is NOT read (gate-3 O5).
        RecommendedTest t = hintFor("api/src/test/java/org/x/SvcTest.java");
        assertThat(t.module()).isEqualTo("api").isNotEqualTo("root");
    }

    @Test
    void commandPresentWhenModuleDerived() {
        RecommendedTest t = hintFor("api/src/test/java/org/x/SvcTest.java");
        assertThat(t.selector()).isEqualTo("SvcTest#t");
        assertThat(t.command()).isEqualTo("./mvnw -pl api test -Dtest=SvcTest#t");
    }

    @Test
    void nullSrcOmitsCommandButKeepsSelectorAndSourcePath() {
        RecommendedTest t = hintFor("somewhere/no-source-dir/SvcTest.java");
        assertThat(t.module()).isNull();
        assertThat(t.command()).isNull();
        assertThat(t.selector()).isEqualTo("SvcTest#t");
        assertThat(t.sourcePath()).isEqualTo("somewhere/no-source-dir/SvcTest.java");
    }
}
