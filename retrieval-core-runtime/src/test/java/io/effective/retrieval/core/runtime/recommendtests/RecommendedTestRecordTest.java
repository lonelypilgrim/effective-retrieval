package io.effective.retrieval.core.runtime.recommendtests;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T007 (FND, FR-009/FR-010) — {@link RecommendedTest} + {@link CoversEntry} + {@link CoverageGap}
 * records: field shape, per-entry tiers, deterministic ranking, null-module ⇒ null command.
 */
class RecommendedTestRecordTest {

    private static RecommendedTest test(String id, int covers, String confidence) {
        List<CoversEntry> entries = new ArrayList<>();
        for (int i = 0; i < covers; i++) {
            entries.add(new CoversEntry("java.method:org.x.C#m" + i + "()", Tier.CALL_EVIDENCE));
        }
        return new RecommendedTest(id, "org.x.CTest", "m", "CTest#m", Tier.CALL_EVIDENCE, confidence,
                entries, "api/src/test/java/org/x/CTest.java", "api",
                "./mvnw -pl api test -Dtest=CTest#m", null);
    }

    @Test
    void carriesPerEntryTiersAndBannerTier() {
        RecommendedTest t = new RecommendedTest("t", "C", "m", "C#m", Tier.CALL_EVIDENCE, "INFERRED",
                List.of(new CoversEntry("a", Tier.CALL_EVIDENCE), new CoversEntry("b", Tier.IMPACT_RADIUS)),
                "p", "api", "cmd", null);
        assertThat(t.tier()).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::tier)
                .containsExactly(Tier.CALL_EVIDENCE, Tier.IMPACT_RADIUS);
        assertThat(t.coversCount()).isEqualTo(2);
    }

    @Test
    void rankOrderIsCoversDescThenConfidenceThenIdAsc() {
        RecommendedTest a = test("z-fewest", 1, "INFERRED");
        RecommendedTest b = test("a-most", 3, "HEURISTIC");
        RecommendedTest c = test("m-mid-inf", 2, "INFERRED");
        RecommendedTest d = test("a-mid-heur", 2, "HEURISTIC");
        List<RecommendedTest> sorted = new ArrayList<>(List.of(a, b, c, d));
        sorted.sort(RecommendedTest.RANK_ORDER);
        // 3-covers first; then the two 2-covers (INFERRED before HEURISTIC); then the 1-cover.
        assertThat(sorted).extracting(RecommendedTest::testId)
                .containsExactly("a-most", "m-mid-inf", "a-mid-heur", "z-fewest");
    }

    @Test
    void confidenceRankTreatsManualAndExactAsTheStrongestBand() {
        // 4a-#2: MANUAL (== certain, 086 band) ranks with EXACT as 0; INFERRED 1; HEURISTIC/unknown 2.
        assertThat(RecommendedTest.confidenceRank("MANUAL")).isZero();
        assertThat(RecommendedTest.confidenceRank("EXACT")).isZero();
        assertThat(RecommendedTest.confidenceRank("INFERRED")).isEqualTo(1);
        assertThat(RecommendedTest.confidenceRank("HEURISTIC")).isEqualTo(2);
        assertThat(RecommendedTest.confidenceRank(null)).isEqualTo(2);
    }

    @Test
    void coversEntryAndCoverageGapShapes() {
        CoversEntry e = new CoversEntry("java.method:org.x.C#m()", Tier.CLASS_NAMING);
        assertThat(e.artifactId()).isEqualTo("java.method:org.x.C#m()");
        assertThat(e.tier()).isEqualTo(Tier.CLASS_NAMING);

        CoverageGap g = CoverageGap.noTestLink("java.method:org.x.C#m()");
        assertThat(g.reason()).isEqualTo("no-test-link");
        assertThat(CoverageGap.notIndexed("x").reason()).isEqualTo("not-indexed");
        assertThat(CoverageGap.kindNotCoverable("x").reason()).isEqualTo("kind-not-coverable");
        assertThat(g.hint()).isNotBlank();
    }
}
