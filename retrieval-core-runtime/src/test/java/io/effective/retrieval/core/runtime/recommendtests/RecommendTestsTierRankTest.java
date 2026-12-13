package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 334 US3 (FR-016..FR-019) — within an evidence-kind band, recommended tests are ranked by how many
 * change-set artifacts they cover BY CALL EVIDENCE before the raw total.
 *
 * <p>The defect this pins: {@code RANK_ORDER} started at {@code coversArtifacts.size()}, counting a name
 * match exactly like a test that reaches the code — even though every {@link CoversEntry} has carried its own
 * {@link Tier} since feature 152 (gate-2 I2) precisely so the distinction would not be flattened. Banding by
 * banner tier happens BEFORE this comparator, so the inversion is strictly intra-band: a test that
 * call-covers one changed artifact and name-covers nine outranked one that call-covers five, and an agent
 * running the top recommendation verified less of its change.
 *
 * <p>The inversion test was observed RED against the unmodified tree.
 */
class RecommendTestsTierRankTest {

    /**
     * FR-016 — the motivating inversion. Both tests band as {@code call-evidence} (banner = strongest
     * per-entry tier), so only the intra-band comparator decides. Pre-334: broad(10) beat deep(5).
     */
    @Test
    void aTestThatCallCoversMoreRanksAheadOfOneThatMerelyCoversMore() {
        RecommendedTest deep = test("test.junit.method:DeepTest#t", 5, 0);
        RecommendedTest broad = test("test.junit.method:BroadTest#t", 1, 9);

        List<RecommendedTest> ranked = ranked(broad, deep);

        assertThat(ranked).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:DeepTest#t", "test.junit.method:BroadTest#t");
        // The old key still says the opposite — proof the new key is what decided.
        assertThat(broad.coversCount()).isEqualTo(10);
        assertThat(deep.coversCount()).isEqualTo(5);
        assertThat(deep.callEvidenceCoversCount()).isEqualTo(5);
        assertThat(broad.callEvidenceCoversCount()).isEqualTo(1);
    }

    /**
     * FR-017 — with equal call-evidence coverage the EXISTING keys decide, in their existing order: total
     * covers DESC first. The new key is a prefix, not a replacement.
     */
    @Test
    void equalCallEvidenceCountsFallThroughToTheExistingTotalCoversKey() {
        RecommendedTest narrow = test("test.junit.method:ANarrowTest#t", 2, 0);
        RecommendedTest wide = test("test.junit.method:ZWideTest#t", 2, 4);

        assertThat(ranked(narrow, wide)).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:ZWideTest#t", "test.junit.method:ANarrowTest#t");
    }

    /** FR-017 — and with both count keys equal, confidence then testId still decide, unchanged. */
    @Test
    void fullyTiedCountsFallThroughToConfidenceThenTestId() {
        RecommendedTest heuristic = test("test.junit.method:AHeuristic#t", 2, 0, "HEURISTIC");
        RecommendedTest inferred = test("test.junit.method:ZInferred#t", 2, 0, "INFERRED");

        assertThat(ranked(heuristic, inferred)).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:ZInferred#t", "test.junit.method:AHeuristic#t");

        RecommendedTest first = test("test.junit.method:AAA#t", 2, 0);
        RecommendedTest second = test("test.junit.method:BBB#t", 2, 0);
        assertThat(ranked(second, first)).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:AAA#t", "test.junit.method:BBB#t");
    }

    /**
     * FR-019 — where nothing in the band covers anything by call evidence, the new key is constant zero and
     * the order is exactly what shipped before 334.
     */
    @Test
    void withNoCallEvidenceAnywhereTheOrderIsUnchanged() {
        RecommendedTest three = test("test.junit.method:ZThree#t", 0, 3);
        RecommendedTest one = test("test.junit.method:AOne#t", 0, 1);
        RecommendedTest two = test("test.junit.method:MTwo#t", 0, 2);

        assertThat(ranked(one, three, two)).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:ZThree#t", "test.junit.method:MTwo#t",
                        "test.junit.method:AOne#t");
    }

    /**
     * TQ-012 (folded from the final review) — the consequence the spec originally DENIED. A capped band
     * keeps its top-N by {@code RANK_ORDER}, and the change-packet's embedded view takes a fixed-size
     * {@code RANK_ORDER} prefix, so reordering within a band necessarily changes WHICH tests survive at
     * either bound. The first draft of FR-018 claimed "the set of recommended tests … is unchanged"; that is
     * true only where no cap binds, and this pins the intended membership where one does.
     *
     * <p>It is the feature working: under a cap of 2, the survivors are the two tests that verify the most
     * of the change by call evidence — not the two that merely mention the most artifacts.
     */
    @Test
    void aCappedBandKeepsTheTestsThatVerifyMostByCallEvidenceNotThoseThatMerelyCoverMost() {
        RecommendedTest broadA = test("test.junit.method:ABroad#t", 1, 9);
        RecommendedTest broadB = test("test.junit.method:BBroad#t", 1, 8);
        RecommendedTest deepA = test("test.junit.method:YDeep#t", 5, 0);
        RecommendedTest deepB = test("test.junit.method:ZDeep#t", 4, 0);

        List<RecommendedTest> topTwo = ranked(broadA, broadB, deepA, deepB).subList(0, 2);

        assertThat(topTwo).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:YDeep#t", "test.junit.method:ZDeep#t");
        // Pre-334 the same cap would have kept the two broad tests (coversCount 10 and 9).
        assertThat(broadA.coversCount()).isEqualTo(10);
        assertThat(deepA.coversCount()).isEqualTo(5);
    }

    /** FR-018 — the per-entry tier labels a recommendation carries are untouched by the ranking change. */
    @Test
    void perEntryTierLabelsAreUnchanged() {
        RecommendedTest mixed = test("test.junit.method:MixedTest#t", 1, 2);

        assertThat(mixed.coversArtifacts()).extracting(CoversEntry::tier)
                .containsExactly(Tier.CALL_EVIDENCE, Tier.CLASS_NAMING, Tier.CLASS_NAMING);
        assertThat(mixed.tier()).isEqualTo(Tier.CALL_EVIDENCE); // banner = strongest per-entry tier
    }

    // ===== helpers =====

    private static List<RecommendedTest> ranked(RecommendedTest... tests) {
        List<RecommendedTest> list = new ArrayList<>(List.of(tests));
        list.sort(RecommendedTest.RANK_ORDER);
        return list;
    }

    private static RecommendedTest test(String testId, int callCovers, int namingCovers) {
        return test(testId, callCovers, namingCovers, "INFERRED");
    }

    private static RecommendedTest test(String testId, int callCovers, int namingCovers, String confidence) {
        List<CoversEntry> covers = new ArrayList<>();
        for (int i = 0; i < callCovers; i++) {
            covers.add(new CoversEntry("java.method:call" + i, Tier.CALL_EVIDENCE));
        }
        for (int i = 0; i < namingCovers; i++) {
            covers.add(new CoversEntry("java.method:name" + i, Tier.CLASS_NAMING));
        }
        Tier banner = callCovers > 0 ? Tier.CALL_EVIDENCE : Tier.CLASS_NAMING;
        return new RecommendedTest(testId, "com.example.Test", "t", "Test#t", banner, confidence, covers,
                "src/test/java/Test.java", "api", "./mvnw -pl api test -Dtest=Test#t", null);
    }
}
