package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T011 (US1, TQ item 1, FR-003/FR-004/FR-005) — per-tier counts/confidence on fixtures: a
 * java.method change-set yields call-evidence + class-naming with ACTUAL confidence (never EXACT); a
 * java.class subject yields class-naming + class-targeted call-evidence (NO declared-method fan-out, I4).
 */
class RecommendTestsReadModelTierTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private static final String M = "java.method:org.x.Svc#save(P)";
    private static final String CLS = "java.class:org.x.Svc";

    /**
     * A graph where:
     * - test T1 covers method M via the 118 join (T1 --same_method_as--> Tsib --calls--> M) → call-evidence.
     * - test T2 names the declaring class Svc (T2 --tests--> Svc) → class-naming (via the C1 second call).
     */
    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(M, "save")
                .clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#savesP", "savesP") // T1's sibling
                .testMethod("test.junit.method:org.x.SvcTest#savesP", "savesP",
                        "api/src/test/java/org/x/SvcTest.java")
                .testMethod("test.junit.method:org.x.SvcNameTest#smoke", "smoke",
                        "api/src/test/java/org/x/SvcNameTest.java")
                // declares: Svc declares M (declaring-class hop for C1).
                .link(CLS, M, "declares", Confidence.EXACT)
                // 118 join: test sibling calls M (INFERRED), test same_method_as sibling.
                .link("java.method:org.x.SvcTest#savesP", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#savesP", "java.method:org.x.SvcTest#savesP",
                        "same_method_as", Confidence.EXACT)
                // class-naming: a test names the declaring class.
                .link("test.junit.method:org.x.SvcNameTest#smoke", CLS, "tests", Confidence.HEURISTIC)
                .build();
    }

    @Test
    void javaMethodYieldsCallEvidenceAndClassNamingNeverExact() {
        RecommendTestsResult r = model.recommend(graph(), List.of(M), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).hasSize(2);
        assertThat(r.countsByTier()).containsEntry("call-evidence", 1).containsEntry("class-naming", 1);

        RecommendedTest call = r.directEvidenceTests().stream()
                .filter(t -> t.tier() == Tier.CALL_EVIDENCE).findFirst().orElseThrow();
        assertThat(call.testId()).isEqualTo("test.junit.method:org.x.SvcTest#savesP");
        assertThat(call.confidence()).isIn("INFERRED", "HEURISTIC");
        assertThat(call.confidence()).isNotEqualTo("EXACT");
        assertThat(call.coversArtifacts()).extracting(CoversEntry::artifactId).containsExactly(M);
        assertThat(call.coversArtifacts().get(0).tier()).isEqualTo(Tier.CALL_EVIDENCE);

        RecommendedTest naming = r.directEvidenceTests().stream()
                .filter(t -> t.tier() == Tier.CLASS_NAMING).findFirst().orElseThrow();
        assertThat(naming.confidence()).isEqualTo("HEURISTIC");
        assertThat(naming.coversArtifacts().get(0).tier()).isEqualTo(Tier.CLASS_NAMING);
    }

    @Test
    void javaClassSubjectYieldsClassNamingNoDeclaredMethodFanOut() {
        // The class subject must surface the class-naming test (T2) without fanning out into M's own tests.
        RecommendTestsResult r = model.recommend(graph(), List.of(CLS), true, 50);
        assertThat(r.ok()).isTrue();
        // Only the class-naming test for Svc; NO per-declared-method (M) call-evidence fan-out (gate-2 I4).
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.SvcNameTest#smoke");
        assertThat(r.directEvidenceTests().get(0).tier()).isEqualTo(Tier.CLASS_NAMING);
    }

    @Test
    void everyRecommendedTestCarriesRunHintsAndModuleApi() {
        RecommendTestsResult r = model.recommend(graph(), List.of(M), true, 50);
        for (RecommendedTest t : r.directEvidenceTests()) {
            assertThat(t.module()).isEqualTo("api");
            assertThat(t.selector()).contains("#");
            assertThat(t.command()).isEqualTo("./mvnw -pl api test -Dtest=" + t.selector());
        }
    }
}
