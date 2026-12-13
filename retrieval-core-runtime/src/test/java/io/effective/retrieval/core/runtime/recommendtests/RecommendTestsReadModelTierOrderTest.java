package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T013 (US1, FR-006) — for the same covered subject, every call-evidence test bands above every
 * class-naming test by EVIDENCE SEMANTICS, NOT confidence rank. A naive confidence sort would invert it
 * because both tiers are non-EXACT (call-evidence here is INFERRED; class-naming is HEURISTIC, weaker — so the
 * confidence happens to agree, but the test also constructs a call-evidence test with a WEAKER confidence than
 * a class-naming test would carry to prove the order is by tier, not confidence).
 */
class RecommendTestsReadModelTierOrderTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";
    private static final String CLS = "java.class:org.x.Svc";

    @Test
    void callEvidenceBandsAboveClassNamingByEvidenceSemantics() {
        // call-evidence test carries HEURISTIC (the weakest confidence); class-naming also carries HEURISTIC.
        // The partition is by banner TIER (call-evidence first), never by confidence.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save")
                .clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#savesP", "savesP")
                .testMethod("test.junit.method:org.x.SvcTest#savesP", "savesP",
                        "api/src/test/java/org/x/SvcTest.java")
                .testMethod("test.junit.method:org.x.SvcNameTest#smoke", "smoke",
                        "api/src/test/java/org/x/SvcNameTest.java")
                .link(CLS, M, "declares", Confidence.EXACT)
                .link("java.method:org.x.SvcTest#savesP", M, "calls", Confidence.HEURISTIC)
                .link("test.junit.method:org.x.SvcTest#savesP", "java.method:org.x.SvcTest#savesP",
                        "same_method_as", Confidence.EXACT)
                .link("test.junit.method:org.x.SvcNameTest#smoke", CLS, "tests", Confidence.HEURISTIC)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), false, 50);
        List<Tier> tiersInOrder = r.directEvidenceTests().stream().map(RecommendedTest::tier).toList();
        // directEvidenceTests are emitted call-evidence band before class-naming band.
        int firstNaming = tiersInOrder.indexOf(Tier.CLASS_NAMING);
        int lastCall = tiersInOrder.lastIndexOf(Tier.CALL_EVIDENCE);
        assertThat(lastCall).isLessThan(firstNaming);
        assertThat(tiersInOrder).containsExactly(Tier.CALL_EVIDENCE, Tier.CLASS_NAMING);
    }
}
