package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 480 (FR-001, FR-005, spec gate r3): the two signals as the BM25 phase ranks them, end to end
 * through {@code search}. The fixtures avoid every query word in names, so the exact and probe phases stay
 * empty and the BM25 phase decides the order.
 */
class IssueQuerySignalsRankingTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

    private static final String LITERAL_QUERY =
            "Can not configure the remember me token validity seconds through \"token-validity-seconds\"";

    private static Artifact member(String type, String summary, String... literals) {
        return memberAt("src/" + type + ".java", type, summary, literals);
    }

    private static Artifact memberAt(String path, String type, String summary, String... literals) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("packageName", "com.acme.q");
        fields.put("returnType", "void");
        // The words go to bodyText; the literal goes only to searchableText/literalText (feature 470).
        fields.put(SearchWeightedFields.BODY, summary);
        if (literals.length > 0) {
            fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of(literals));
        }
        String id = "java.method:com.acme.q." + type + "#run()";
        return new Artifact(id, "java.method", "app", "run", "com.acme.q." + type + "#run", summary, id,
                path, fields, "test-fixture", "gen-1",
                List.of(new Evidence("test-fixture", path, 1, 1, "run", "fixture", Confidence.EXACT)));
    }

    private static LuceneArtifactSearch index(double leadBoost, double literalFraction, Artifact... artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifacts), "gen-1");
        search.setIssueSignalsForTests(leadBoost, literalFraction);
        return search;
    }

    private static List<String> bm25Ids(LuceneArtifactSearch search, String query) {
        List<RankedResult> rows = search.search(query, null, null, CONTROLS);
        assertThat(rows).allSatisfy(row -> assertThat(row.matchPhase()).isEqualTo(MatchPhase.BM25));
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static Artifact[] tieBreakTrap() {
        // Aaa sorts first by id and holds the words only; Zzz holds the same words AND the literal, so its
        // longer body scores a little lower on words alone.
        return new Artifact[] {
                member("Aaa", "remember me token validity seconds configure"),
                member("Zzz", "remember me token validity seconds configure", "token-validity-seconds"),
                member("Mid", "remember me cookie")};
    }

    // ---- the knee (FR-005 normalization)

    @Test
    void theKneeIsTheIdentityWhenNothingExceedsOne() {
        double[] scores = {1.0, 0.6, 0.2};
        IssueQuerySignals.kneeNormalize(scores, 0.25);
        assertThat(scores).containsExactly(1.0, 0.6, 0.2);
    }

    @Test
    void theKneeKeepsEveryScoreAtOrBelowItAndTheStrictOrderAboveIt() {
        double[] scores = {2.0, 1.5, 1.0, 0.4, 0.25, 0.1};
        IssueQuerySignals.kneeNormalize(scores, 0.25);

        assertThat(scores[0]).isEqualTo(1.0);
        assertThat(scores[0]).isGreaterThan(scores[1]);
        assertThat(scores[1]).isGreaterThan(scores[2]);
        assertThat(scores[2]).isGreaterThan(scores[3]);
        assertThat(scores[3]).isGreaterThan(0.25);
        assertThat(scores[4]).isEqualTo(0.25);
        assertThat(scores[5]).isEqualTo(0.1);
    }

    @Test
    void atAKneeOfZeroOrBelowTheMapIsAPlainRescaleThatFixesZero() {
        double[] zero = {2.0, 1.0, 0.0};
        IssueQuerySignals.kneeNormalize(zero, 0.0);
        assertThat(zero).containsExactly(1.0, 0.5, 0.0);
        double[] negative = {2.0, 1.0, 0.0};
        IssueQuerySignals.kneeNormalize(negative, -3.0);
        assertThat(negative).containsExactly(1.0, 0.5, 0.0);
    }

    @Test
    void atAKneeOfOneEveryRowAboveItCollapsesToOneTheDocumentedLimit() {
        // minScore = 1.0 admits only rows at 1.0; there the boosted rows tie with the unboosted top and the
        // id breaks the tie, as for any tie today (FR-005, spec gate r4). Admission is still preserved.
        double[] scores = {2.0, 1.5, 1.0, 0.9};
        IssueQuerySignals.kneeNormalize(scores, 1.0);
        assertThat(scores).containsExactly(1.0, 1.0, 1.0, 0.9);
    }

    // ---- FR-005 end to end

    @Test
    void withoutTheBoostTheTrapIsLiveTheWordsOnlyMemberRanksFirst() {
        assertThat(bm25Ids(index(1.0, 0.0, tieBreakTrap()), LITERAL_QUERY).get(0)).contains("Aaa");
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.5, 1.0})
    void theLiteralHolderRanksFirstEvenWhenItsIdSortsLast(double fraction) {
        // With a clamp at 1.0 both rows tie and the id tiebreak puts Aaa first (spec gate r3 Critical).
        assertThat(bm25Ids(index(1.0, fraction, tieBreakTrap()), LITERAL_QUERY).get(0)).contains("Zzz");
    }

    @Test
    void twoLiteralHoldersKeepTheirWordsOrderAtFullFraction() {
        Artifact strong = member("Ppp", "remember me token validity seconds configure", "token-validity-seconds");
        Artifact weak = member("Bbb", "remember me token validity", "token-validity-seconds");
        Artifact words = member("Aaa", "remember me token validity seconds configure");

        List<String> base = bm25Ids(index(1.0, 0.0, strong, weak, words), LITERAL_QUERY);
        List<String> boosted = bm25Ids(index(1.0, 1.0, strong, weak, words), LITERAL_QUERY);

        assertThat(base.indexOf(strong.id())).isLessThan(base.indexOf(weak.id()));
        assertThat(boosted.subList(0, 2)).containsExactly(strong.id(), weak.id());
    }

    @Test
    void theBoostNeverDropsARowTheUnboostedSearchAdmitted() {
        Artifact[] all = {member("Aaa", "remember me token validity seconds configure"),
                member("Zzz", "remember me token validity seconds configure", "token-validity-seconds"),
                member("Ccc", "token validity"), member("Ddd", "seconds"), member("Eee", "remember")};

        List<String> base = bm25Ids(index(1.0, 0.0, all), LITERAL_QUERY);
        List<String> boosted = bm25Ids(index(1.0, 1.0, all), LITERAL_QUERY);

        assertThat(base).hasSizeGreaterThan(2);
        assertThat(boosted).containsAll(base);
    }

    // ---- FR-001 / FR-002 end to end

    @Test
    void theLeadLineWordsOutrankTheBodyWordsWhenWeighted() {
        String query = "Blueprint lookup fails\n\nthe properties component resolver handles placeholders";
        Artifact leadMatch = member("Zzz", "blueprint lookup");
        Artifact bodyMatch = member("Aaa", "properties component resolver placeholders");

        assertThat(bm25Ids(index(1.0, 0.0, leadMatch, bodyMatch), query).get(0)).isEqualTo(bodyMatch.id());
        assertThat(bm25Ids(index(3.0, 0.0, leadMatch, bodyMatch), query).get(0)).isEqualTo(leadMatch.id());
    }

    @Test
    void aSingleLineOrTraceQueryRanksExactlyAsTodayWhateverTheLeadWeight() {
        Artifact a = member("Zzz", "blueprint lookup");
        Artifact b = member("Aaa", "properties component resolver placeholders");
        for (String query : List.of("blueprint lookup with properties component resolver placeholders",
                "Blueprint lookup fails\n\tat properties component resolver placeholders")) {
            List<RankedResult> today = index(1.0, 0.0, a, b).search(query, null, null, CONTROLS);
            List<RankedResult> weighted = index(3.0, 0.0, a, b).search(query, null, null, CONTROLS);
            assertThat(weighted).isEqualTo(today);
        }
    }

    @Test
    void anEntrantNeverPushesAnAdmittedRowOffTheCandidateList() {
        // bm25MaxCandidates = 3: the boosted re-search returns 3 + |ids| rows, so the literal-only entrant
        // joins without displacing any of the three the unboosted search returned.
        RetrievalControls tight = new RetrievalControls(0.0, 20, 32768, 8, 8, 3, true, Set.of(), Set.of());
        Artifact[] all = {member("Aaa", "remember me token validity seconds configure"),
                member("Bbb", "remember me token validity"), member("Ccc", "remember me token"),
                member("Ddd", "remember me"), member("Zzz", "unrelated words entirely", "token-validity-seconds")};

        List<String> base = index(1.0, 0.0, all).search(LITERAL_QUERY, null, null, tight).stream()
                .map(RankedResult::artifactId).toList();
        List<String> boosted = index(1.0, 1.0, all).search(LITERAL_QUERY, null, null, tight).stream()
                .map(RankedResult::artifactId).toList();

        assertThat(base).hasSize(3).doesNotContain(all[4].id());
        assertThat(boosted).containsAll(base).contains(all[4].id());
    }

    @Test
    void aHolderAlreadyOnThePageLeavesItsSpareSlotEmpty() {
        // Diff gate r1: bm25MaxCandidates = 3 and the holder Aaa is already in the unboosted top 3. The boosted
        // search asks for 3 + 1 rows, and the fourth (Ddd) gained nothing from the boost: at minScore 0 it would
        // be admitted unless the boosted page is cut back to the unboosted page plus holders.
        RetrievalControls tight = new RetrievalControls(0.0, 20, 32768, 8, 8, 3, true, Set.of(), Set.of());
        Artifact[] all = {member("Aaa", "remember me token validity seconds configure", "token-validity-seconds"),
                member("Bbb", "remember me token validity"), member("Ccc", "remember me token"),
                member("Ddd", "remember me")};

        List<String> base = index(1.0, 0.0, all).search(LITERAL_QUERY, null, null, tight).stream()
                .map(RankedResult::artifactId).toList();
        List<String> boosted = index(1.0, 1.0, all).search(LITERAL_QUERY, null, null, tight).stream()
                .map(RankedResult::artifactId).toList();

        assertThat(base).hasSize(3).contains(all[0].id()).doesNotContain(all[3].id());
        assertThat(boosted).containsExactlyInAnyOrderElementsOf(base);
    }

    @Test
    void aBoostedTestScopeRowIsDerankedOnceBeforeTheKnee() {
        // Same words, same literal: raw scores tie at 2M. The test-scope twin sorts first by id, is deranked by
        // the default 0.7 BEFORE the knee, and must not be deranked again after it.
        Artifact testTwin = memberAt("src/test/java/Aaa.java", "Aaa", "remember me token validity seconds configure",
                "token-validity-seconds");
        Artifact prodTwin = member("Zzz", "remember me token validity seconds configure", "token-validity-seconds");

        List<RankedResult> rows = index(1.0, 1.0, testTwin, prodTwin).search(LITERAL_QUERY, null, null, CONTROLS);
        double[] expected = {2.0, 2.0 * 0.7};
        IssueQuerySignals.kneeNormalize(expected, CONTROLS.minScore());

        assertThat(rows.get(0).artifactId()).isEqualTo(prodTwin.id());
        assertThat(rows.get(0).score()).isCloseTo(expected[0], org.assertj.core.data.Offset.offset(1e-6));
        assertThat(rows.get(1).score()).isCloseTo(expected[1], org.assertj.core.data.Offset.offset(1e-6));
    }
}
