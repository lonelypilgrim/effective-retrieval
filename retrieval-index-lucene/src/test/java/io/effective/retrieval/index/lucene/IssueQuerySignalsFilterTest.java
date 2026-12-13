package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.TermInSetQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 480 (FR-005): the literal boost under the BM25 phase's filters, across several candidates, and as
 * the query it builds. Rarity is counted where the phase searches, so a literal that is common only in code
 * the caller filtered out is still rare.
 */
class IssueQuerySignalsFilterTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    private static final RetrievalControls PROD_ONLY = CONTROLS.withQueryFilters(
            new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of()));
    private static final String QUERY =
            "Can not configure the remember me token validity seconds through \"token-validity-seconds\"";

    private static Artifact member(String path, String type, String body, String... literals) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("packageName", "com.acme.q");
        fields.put("returnType", "void");
        fields.put(SearchWeightedFields.BODY, body);
        if (literals.length > 0) {
            fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of(literals));
        }
        String id = "java.method:com.acme.q." + type + "#run()";
        return new Artifact(id, "java.method", "app", "run", "com.acme.q." + type + "#run", "summary", id,
                path, fields, "test-fixture", "gen-1",
                List.of(new Evidence("test-fixture", path, 1, 1, "run", "fixture", Confidence.EXACT)));
    }

    private static LuceneArtifactSearch index(double literalFraction, List<Artifact> artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(artifacts, "gen-1");
        search.setIssueSignalsForTests(1.0, literalFraction);
        return search;
    }

    private static List<String> ids(LuceneArtifactSearch search, String query, RetrievalControls controls) {
        return search.search(query, null, null, controls).stream().map(RankedResult::artifactId).toList();
    }

    /** One production holder of the literal, six test-scope holders, and a words-only production member. */
    private static List<Artifact> mostlyTestHolders() {
        List<Artifact> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            all.add(member("src/test/java/T" + i + "Test.java", "T" + i + "Test", "unrelated fixture body",
                    "token-validity-seconds"));
        }
        all.add(member("src/main/java/Zzz.java", "Zzz", "remember me token validity", "token-validity-seconds"));
        all.add(member("src/main/java/Aaa.java", "Aaa", "remember me token validity seconds configure"));
        return all;
    }

    @Test
    void unfilteredTheLiteralIsCommonSoNothingIsBoosted() throws Exception {
        LuceneArtifactSearch search = index(0.5, mostlyTestHolders());
        assertThat(search.rareLiteralIdsForTest(QUERY, 5)).isEmpty();   // 7 holders > 5
    }

    @Test
    void underTheProdFilterTheSameLiteralIsRareAndItsOneHolderRanksFirst() {
        List<String> base = ids(index(0.0, mostlyTestHolders()), QUERY, PROD_ONLY);
        List<String> boosted = ids(index(0.5, mostlyTestHolders()), QUERY, PROD_ONLY);

        assertThat(base.get(0)).contains("Aaa");
        assertThat(boosted.get(0)).contains("Zzz");
        assertThat(boosted).noneMatch(id -> id.contains("Test#"));
    }

    @Test
    void underTheProdFilterNoTestScopeRowIsEverAdmittedByTheBoostedQuery() {
        // Test-scope holders that ALSO carry the query words: the boosted query would admit them on words alone
        // if it lost both the outer filters and the admitted() cut. Ids are unique in the index, so the outer
        // filter alone has no same-id copy to exclude; admitted() is the second wall (diff gate r1, disclosed).
        List<Artifact> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            all.add(member("src/test/java/W" + i + "Test.java", "W" + i + "Test",
                    "remember me token validity seconds configure", "token-validity-seconds"));
        }
        all.add(member("src/main/java/Zzz.java", "Zzz", "remember me token validity", "token-validity-seconds"));
        List<String> boosted = ids(index(1.0, all), QUERY, PROD_ONLY);

        assertThat(boosted).containsExactly("java.method:com.acme.q.Zzz#run()");
    }

    @Test
    void idsFromSeveralCandidatesAreUnioned() throws Exception {
        LuceneArtifactSearch search = index(0.5, List.of(
                member("src/A.java", "Aaa", "x", "token-validity-seconds"),
                member("src/B.java", "Bbb", "y", "use-secure-cookie"),
                member("src/C.java", "Ccc", "z", "unrelated")));

        Set<String> got = search.rareLiteralIdsForTest(
                "set token-validity-seconds and use-secure-cookie together", 5);

        assertThat(got).hasSize(2).allMatch(id -> id.contains("Aaa") || id.contains("Bbb"));
    }

    @Test
    void twoLiteralsInOneMemberDoNotStack() {
        Artifact both = member("src/A.java", "Aaa", "remember me token validity seconds configure",
                "token-validity-seconds", "use-secure-cookie");
        Artifact one = member("src/B.java", "Bbb", "remember me token validity seconds configure",
                "token-validity-seconds");
        String query = QUERY + " and \"use-secure-cookie\"";

        List<RankedResult> rows = index(0.5, List.of(both, one)).search(query, null, null, CONTROLS);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).score()).isEqualTo(rows.get(1).score());
    }

    @Test
    void aSingleLineQueryStillEarnsTheLiteralBoost() {
        // FR-002 scopes the "no change" promise to lead weighting; the literal boost needs no lead line.
        List<Artifact> all = List.of(
                member("src/A.java", "Aaa", "remember me token validity seconds configure"),
                member("src/Z.java", "Zzz", "remember me token validity seconds configure", "token-validity-seconds"));
        assertThat(ids(index(0.0, all), QUERY, CONTROLS).get(0)).contains("Aaa");
        assertThat(ids(index(0.5, all), QUERY, CONTROLS).get(0)).contains("Zzz");
    }

    @Test
    void aQueryWhoseOnlyLiteralNoMemberHoldsIsRankedExactlyAsToday() {
        List<Artifact> all = List.of(
                member("src/A.java", "Aaa", "remember me token validity seconds configure"),
                member("src/B.java", "Bbb", "remember me token", "something-else"));
        assertThat(index(0.5, all).search(QUERY, null, null, CONTROLS))
                .isEqualTo(index(0.0, all).search(QUERY, null, null, CONTROLS));
    }

    @Test
    void theBoostIsOneConstantScoreClauseBesideTheUntouchedTokenQuery() {
        BooleanQuery token = LuceneArtifactSearch.buildBm25FieldQuery(List.of("remember", "token"),
                SearchSettings.FieldWeights.DEFAULT);
        Set<String> kept = new LinkedHashSet<>(List.of("id-1", "id-2"));

        BooleanQuery outer = (BooleanQuery) IssueQuerySignals.withLiteralBoost(token, kept, 3.5f);

        assertThat(outer.clauses()).hasSize(2).allMatch(c -> c.occur() == BooleanClause.Occur.SHOULD);
        assertThat(outer.clauses().get(0).query()).isSameAs(token);
        BoostQuery boost = (BoostQuery) outer.clauses().get(1).query();
        assertThat(boost.getBoost()).isEqualTo(3.5f);
        ConstantScoreQuery constant = (ConstantScoreQuery) boost.getQuery();
        assertThat(constant.getQuery()).isInstanceOf(TermInSetQuery.class);
        assertThat(((TermInSetQuery) constant.getQuery()).getTermsCount()).isEqualTo(2);
        assertThat(((TermInSetQuery) constant.getQuery()).getField()).isEqualTo(LuceneIndexSchema.ID);
    }

    @Test
    void theOuterQueryWrapsAnyTokenQueryIncludingANonBooleanOne() {
        BooleanQuery outer = (BooleanQuery) IssueQuerySignals.withLiteralBoost(new MatchAllDocsQuery(), Set.of("x"), 1f);
        assertThat(outer.clauses().get(0).query()).isInstanceOf(MatchAllDocsQuery.class);
    }

    @Test
    void aCrlfTitleOverBodyIsWeightedLikeALfOne() {
        List<Artifact> all = List.of(member("src/Z.java", "Zzz", "blueprint lookup"),
                member("src/A.java", "Aaa", "properties component resolver placeholders"));
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(all, "gen-1");
        search.setIssueSignalsForTests(3.0, 0.0);

        List<String> lf = ids(search, "Blueprint lookup fails\n\nthe properties component resolver handles placeholders",
                CONTROLS);
        List<String> crlf = ids(search,
                "Blueprint lookup fails\r\n\r\nthe properties component resolver handles placeholders", CONTROLS);

        assertThat(crlf).isEqualTo(lf);
        assertThat(lf.get(0)).contains("Zzz");
    }

    @Test
    void aRefusedNominationSkipsThatCandidateAndTheOthersStillCount() throws Exception {
        LuceneArtifactSearch search = index(0.5, List.of(
                member("src/A.java", "Aaa", "x", "token-validity-seconds"),
                member("src/B.java", "Bbb", "y", "use-secure-cookie")));
        String query = "set token-validity-seconds and use-secure-cookie together";

        Set<String> got = search.rareLiteralIdsRefusingForTest(query, 5, q -> q.toString().contains("validity"));

        assertThat(got).hasSize(1).allMatch(id -> id.contains("Bbb"));
        assertThat(search.rareLiteralIdsRefusingForTest(query, 5, q -> true)).isEmpty();
    }
}
