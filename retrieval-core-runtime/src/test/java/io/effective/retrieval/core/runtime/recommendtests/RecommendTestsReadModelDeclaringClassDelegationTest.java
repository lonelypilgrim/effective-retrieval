package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T012 (US1, gate-2 C1 mechanism probe + gate-3 I3 cross-walk precedence) — the {@code class-naming}
 * tests for a {@code java.method} subject are produced by a SECOND delegated {@code coverage(declaringClassId)}
 * call (declaring class resolved via the inbound {@code declares} edge) UNIONED with the method walk; the union
 * dedupes by testId; a test that is BOTH call-evidence AND class-naming for the SAME subject yields a SINGLE
 * CoversEntry at call-evidence (the class-naming entry is suppressed, not re-emitted).
 */
class RecommendTestsReadModelDeclaringClassDelegationTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private static final String M = "java.method:org.x.Svc#save(P)";
    private static final String CLS = "java.class:org.x.Svc";

    @Test
    void classNamingComesFromTheSecondDeclaringClassDelegationNotTheMethodWalk() {
        // The class-naming test T2 names the CLASS, not the method. It is reachable ONLY via the second
        // coverage(declaringClassId) call. Remove the `declares` edge and the class-naming test disappears —
        // proving the mechanism (a missed declaring-class hop is a real failure).
        GraphSnapshot withHop = base()
                .link(CLS, M, "declares", Confidence.EXACT)
                .build();
        GraphSnapshot withoutHop = base().build();

        RecommendTestsResult withResult = model.recommend(withHop, List.of(M), false, 50);
        assertThat(withResult.directEvidenceTests()).extracting(RecommendedTest::testId)
                .contains("test.junit.method:org.x.SvcNameTest#smoke");

        RecommendTestsResult withoutResult = model.recommend(withoutHop, List.of(M), false, 50);
        assertThat(withoutResult.directEvidenceTests()).extracting(RecommendedTest::testId)
                .doesNotContain("test.junit.method:org.x.SvcNameTest#smoke");
    }

    @Test
    void unionDedupesByTestId() {
        // A single test both calls M (call-evidence on the method walk) AND names the class Svc (class-naming
        // on the second class call). It must appear ONCE — the union dedupes by testId.
        GraphSnapshot g = base()
                .link(CLS, M, "declares", Confidence.EXACT)
                // make the naming test ALSO a caller of M via the 118 join.
                .method("java.method:org.x.SvcNameTest#smoke", "smoke")
                .link("java.method:org.x.SvcNameTest#smoke", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcNameTest#smoke", "java.method:org.x.SvcNameTest#smoke",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), false, 50);
        assertThat(r.directEvidenceTests()).filteredOn(
                        t -> t.testId().equals("test.junit.method:org.x.SvcNameTest#smoke"))
                .hasSize(1);
    }

    @Test
    void crossWalkPrecedenceCallEvidenceSuppressesClassNamingForSameSubject() {
        // The SAME test holds call-evidence on M AND class-naming on M's declaring class. For the subject M it
        // must carry a SINGLE CoversEntry at call-evidence (the class-naming entry for M is suppressed).
        GraphSnapshot g = base()
                .link(CLS, M, "declares", Confidence.EXACT)
                .method("java.method:org.x.SvcNameTest#smoke", "smoke")
                .link("java.method:org.x.SvcNameTest#smoke", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcNameTest#smoke", "java.method:org.x.SvcNameTest#smoke",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), false, 50);
        RecommendedTest crossWalk = r.directEvidenceTests().stream()
                .filter(t -> t.testId().equals("test.junit.method:org.x.SvcNameTest#smoke"))
                .findFirst().orElseThrow();
        assertThat(crossWalk.tier()).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(crossWalk.coversArtifacts()).filteredOn(e -> e.artifactId().equals(M)).hasSize(1);
        assertThat(crossWalk.coversArtifacts().stream().filter(e -> e.artifactId().equals(M))
                .findFirst().orElseThrow().tier()).isEqualTo(Tier.CALL_EVIDENCE);
    }

    /** Base graph (no `declares` edge): M, its declaring class, a 118-join call-evidence test, a naming test. */
    private static RecommendTestsFixtures.Builder base() {
        return RecommendTestsFixtures.builder()
                .method(M, "save")
                .clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#savesP", "savesP")
                .testMethod("test.junit.method:org.x.SvcTest#savesP", "savesP",
                        "api/src/test/java/org/x/SvcTest.java")
                .testMethod("test.junit.method:org.x.SvcNameTest#smoke", "smoke",
                        "api/src/test/java/org/x/SvcNameTest.java")
                .link("java.method:org.x.SvcTest#savesP", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#savesP", "java.method:org.x.SvcTest#savesP",
                        "same_method_as", Confidence.EXACT)
                .link("test.junit.method:org.x.SvcNameTest#smoke", CLS, "tests", Confidence.HEURISTIC);
    }
}
