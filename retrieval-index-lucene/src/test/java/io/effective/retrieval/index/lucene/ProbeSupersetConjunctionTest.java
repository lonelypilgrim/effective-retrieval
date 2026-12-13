package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.junit.jupiter.api.Test;

/**
 * Feature 497 (US1, TQ-001/TQ-002a) — the identifier probe's domain-core wildcards are ONE conjunction.
 *
 * <p>The 0.95 tier accepts a name only when its domain core contains EVERY query domain-core token
 * ({@code core.containsAll(queryDomainCore)}), so a document that carries one of them and not the
 * others can never be accepted. Feature 090's per-token {@code SHOULD} wildcards matched it anyway,
 * and the probe decompressed it only to throw it away: on CAMEL a long issue-text query loaded a median
 * of 87,957 stored documents and accepted none. These assertions are COUNTS and clause shapes, which
 * are the same on every host; nothing here asserts a duration.
 */
class ProbeSupersetConjunctionTest {

    private static final String SRC = "module/src/main/java/com/example/";

    private static LuceneArtifactSearch indexed(String... names) {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        for (String name : names) {
            artifacts.add(artifact("java.class:com.example." + name, "java.class", "core", name,
                    "com.example." + name, "summary text for " + name, SRC + name + ".java"));
        }
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(artifacts, "generation-497");
        return search;
    }

    /** Each name carries some of {alpha, beta, gamma}; none carries all three. */
    private static LuceneArtifactSearch oneTokenEach() {
        return indexed("AlphaWidgetDao", "BetaWidgetService", "GammaHelperDao", "AlphaGammaDao", "DeltaDao");
    }

    private static List<String> domainCore(LuceneArtifactSearch search, String query) {
        SearchSettings settings = search.currentSettingsForTest();
        return AffixStripper.domainCore(query, settings.affixPrefixes(), settings.affixSuffixes());
    }

    private static LuceneArtifactSearch.ProbeUnits units(LuceneArtifactSearch search, String query) {
        return search.probeUnits(LuceneIndexSchema.normalize(query), domainCore(search, query));
    }

    /** Feature 090's shape, kept here only as the reference: every unit a flat SHOULD clause. */
    private static Query flatReference(LuceneArtifactSearch.ProbeUnits units, int k) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Query fixed : units.fixed()) {
            builder.add(fixed, BooleanClause.Occur.SHOULD);
        }
        for (Query wildcard : units.domainCore().subList(0, k)) {
            builder.add(wildcard, BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    private static Set<String> matchedIds(LuceneArtifactSearch search, Query query) throws IOException {
        try (DirectoryReader reader = DirectoryReader.open(search.currentDirectory())) {
            IndexSearcher searcher = new IndexSearcher(reader);
            Set<String> ids = new TreeSet<>();
            for (ScoreDoc doc : searcher.search(query, Math.max(1, reader.numDocs())).scoreDocs) {
                ids.add(searcher.storedFields().document(doc.doc).get(LuceneIndexSchema.ID));
            }
            return ids;
        }
    }

    // ---------------------------------------------------------------- (a) red-first counts

    @Test
    void aNameCarryingSomeButNotAllDomainCoreTokensIsNeverMaterialized() throws IOException {
        LuceneArtifactSearch search = oneTokenEach();
        assertThat(domainCore(search, "AlphaBetaGamma")).containsExactly("alpha", "beta", "gamma");
        // Precondition, so the count below is not vacuous: the per-token shape DOES match four of them.
        LuceneArtifactSearch.ProbeUnits units = units(search, "AlphaBetaGamma");
        assertThat(matchedIds(search, flatReference(units, units.domainCore().size()))).hasSize(4);

        search.resetIdentifierProbeDocumentsMaterializedForTest();
        List<RankedResult> rows = search.searchCandidates("AlphaBetaGamma", null, null, DEFAULT_CONTROLS);

        assertThat(search.identifierProbeDocumentsMaterializedForTest())
                .as("no stored document can satisfy containsAll([alpha, beta, gamma]), so none is loaded")
                .isZero();
        assertThat(rows).noneMatch(row -> row.matchPhase() == MatchPhase.PROBE);
        assertThat(rows).containsExactlyElementsOf(new MultiTokenParityOracle().searchCandidates(
                search.currentDirectory(), "AlphaBetaGamma", null, null, DEFAULT_CONTROLS));
    }

    @Test
    void theCountEqualsTheAcceptedDocumentsWhenOnlyTheDomainCoreTierCanMatch() throws IOException {
        // [organization, unit] is the query's core; only the first name holds both. The second holds one
        // and was loaded and discarded under the per-token shape.
        LuceneArtifactSearch search = indexed("IbatisOrganizationUnitDao", "IbatisOrganizationDao",
                "UnitConverterService");
        assertThat(domainCore(search, "OrganizationUnitService")).containsExactly("organization", "unit");
        LuceneArtifactSearch.ProbeUnits units = units(search, "OrganizationUnitService");
        assertThat(matchedIds(search, flatReference(units, units.domainCore().size()))).hasSize(3);

        search.resetIdentifierProbeDocumentsMaterializedForTest();
        List<RankedResult> rows = search.searchCandidates("OrganizationUnitService", null, null,
                DEFAULT_CONTROLS);

        assertThat(search.identifierProbeDocumentsMaterializedForTest()).isEqualTo(1);
        List<RankedResult> probe = rows.stream().filter(r -> r.matchPhase() == MatchPhase.PROBE).toList();
        assertThat(probe).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.IbatisOrganizationUnitDao");
        assertThat(probe.get(0).score()).isCloseTo(0.95, within(0.0001));
        assertThat(rows).containsExactlyElementsOf(new MultiTokenParityOracle().searchCandidates(
                search.currentDirectory(), "OrganizationUnitService", null, null, DEFAULT_CONTROLS));
    }

    // ---------------------------------------------------------------- (b) k = 0 structure

    @Test
    void withNoDomainCoreTokenTheQueryIsTheFourFixedClausesAndNothingElse() {
        LuceneArtifactSearch search = oneTokenEach();
        LuceneArtifactSearch.ProbeUnits units = units(search, "--");
        assertThat(units.domainCore()).isEmpty();

        BooleanQuery query = (BooleanQuery) LuceneArtifactSearch.probeCandidateQuery(units, 0);

        assertThat(query.clauses()).hasSize(4);
        assertThat(query.clauses()).extracting(BooleanClause::query).containsExactlyElementsOf(units.fixed());
        assertThat(query.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.SHOULD);
    }

    @Test
    void aPrefixOfZeroDropsTheConjunctionEvenWhenUnitsExist() {
        // 388 re-caps to a prefix; k = 0 must not leave an empty conjunction behind (it would match
        // nothing, but the shape is pinned so a rewrite-time count is the fixed clauses alone).
        LuceneArtifactSearch search = oneTokenEach();
        LuceneArtifactSearch.ProbeUnits units = units(search, "AlphaBetaGamma");
        assertThat(units.domainCore()).hasSize(3);

        BooleanQuery query = (BooleanQuery) LuceneArtifactSearch.probeCandidateQuery(units, 0);

        assertThat(query.clauses()).extracting(BooleanClause::query).containsExactlyElementsOf(units.fixed());
    }

    // ---------------------------------------------------------------- (c) k >= 1 structure

    @Test
    void oneDomainCoreTokenIsWrappedAsAOneClauseConjunctionWithTheSameCandidates() throws IOException {
        LuceneArtifactSearch search = indexed("IbatisOrganizationDao", "OrganizationalChart", "Order");
        LuceneArtifactSearch.ProbeUnits units = units(search, "Organization");
        assertThat(units.domainCore()).hasSize(1);

        BooleanQuery query = (BooleanQuery) LuceneArtifactSearch.probeCandidateQuery(units, 1);

        assertThat(query.clauses()).hasSize(5);
        assertThat(query.clauses().subList(0, 4)).extracting(BooleanClause::query)
                .containsExactlyElementsOf(units.fixed());
        BooleanClause conjunction = query.clauses().get(4);
        assertThat(conjunction.occur()).isEqualTo(BooleanClause.Occur.SHOULD);
        BooleanQuery inner = (BooleanQuery) conjunction.query();
        assertThat(inner.clauses()).extracting(BooleanClause::query)
                .containsExactly(units.domainCore().get(0));
        assertThat(inner.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.FILTER);
        assertThat(matchedIds(search, query)).isEqualTo(matchedIds(search, flatReference(units, 1)))
                .hasSize(2);
    }

    @Test
    void theConjunctionHoldsExactlyThePrefixItWasAskedFor() {
        LuceneArtifactSearch search = oneTokenEach();
        LuceneArtifactSearch.ProbeUnits units = units(search, "AlphaBetaGamma");

        BooleanQuery query = (BooleanQuery) LuceneArtifactSearch.probeCandidateQuery(units, 2);

        assertThat(query.clauses()).hasSize(5);
        BooleanQuery inner = (BooleanQuery) query.clauses().get(4).query();
        assertThat(inner.clauses()).extracting(BooleanClause::query)
                .containsExactlyElementsOf(units.domainCore().subList(0, 2));
        assertThat(inner.clauses()).allMatch(c -> c.occur() == BooleanClause.Occur.FILTER);
    }

    // ---------------------------------------------------------------- (d) named shape (TQ-002a)

    @Test
    void anAffixedTypeIsStillFoundAtTheDomainCoreTierWhenNoContainsClauseMatchesIt() throws IOException {
        LuceneArtifactSearch search = indexed("IbatisOrganizationDao", "ServiceLocator");
        LuceneArtifactSearch.ProbeUnits units = units(search, "OrganizationService");
        for (Query fixed : units.fixed()) {
            assertThat(matchedIds(search, fixed)).as("fixed clause %s", fixed).isEmpty();
        }

        List<RankedResult> rows = search.search("OrganizationService", null, null, DEFAULT_CONTROLS);

        RankedResult affixed = rows.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.IbatisOrganizationDao"))
                .findFirst().orElseThrow();
        assertThat(affixed.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(affixed.score()).isCloseTo(0.95, within(0.0001));
        assertThat(affixed.explanation()).isEqualTo("Affix-stripped domain-core probe match");
        assertThat(affixed.matchedTokens()).containsExactly("organization");
    }

    @Test
    void aNonAsciiNameKeepsEveryAsciiConstituentAsASubstringOfItsNormalizedForm() throws IOException {
        // Non-ASCII characters are separators for the constituents and fold (İ -> i + U+0307, a length
        // change) only inside nameNormalized, so each ASCII run survives as a substring. The query's core
        // [organizaci, n, unit] keeps the stray one-letter run "n" that the separator cut off.
        LuceneArtifactSearch search = indexed("\u0130Organizaci\u00f3nUnitDao", "UnitDao", "OrganizaciaDao");
        assertThat(domainCore(search, "Organizaci\u00f3nUnit")).containsExactly("organizaci", "n", "unit");
        search.resetIdentifierProbeDocumentsMaterializedForTest();

        List<RankedResult> rows = search.searchCandidates("Organizaci\u00f3nUnit", null, null, DEFAULT_CONTROLS);

        assertThat(search.identifierProbeDocumentsMaterializedForTest())
                .as("only the name holding all three runs is a candidate").isEqualTo(1);
        RankedResult hit = rows.stream().filter(r -> r.matchPhase() == MatchPhase.PROBE).findFirst().orElseThrow();
        assertThat(hit.artifactId()).isEqualTo("java.class:com.example.\u0130Organizaci\u00f3nUnitDao");
        assertThat(hit.score()).isCloseTo(0.95, within(0.0001));
    }

    // ---------------------------------------------------------------- (e) seam isolation

    @Test
    void aSingleTokenQueryMovesOnlyTheIdentifierProbeCounter() {
        LuceneArtifactSearch search = indexed("AlphaOne", "AlphaTwo", "Beta");
        search.resetIdentifierProbeDocumentsMaterializedForTest();
        search.resetProbeDocumentsMaterializedForTest();

        search.searchCandidates("Alpha", null, null, DEFAULT_CONTROLS);

        assertThat(search.identifierProbeDocumentsMaterializedForTest())
                .as("AlphaOne and AlphaTwo are loaded by the CONTAINS tier").isEqualTo(2);
        assertThat(search.probeDocumentsMaterializedForTest())
                .as("the multi-token probe needs two whitespace tokens and does not run").isZero();
    }

    @Test
    void featureThreeFourteensPinnedMultiTokenCountIsUnmovedByTheIdentifierProbe() {
        // ProbePredicatePushdownTest's ten documents: every name matches *alpha*, two carry "beta".
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("java.class:AlphaOne", "java.class", "module", "AlphaOne",
                "org.example.AlphaOne", "alpha one beta payload", "src/AlphaOne.java"));
        artifacts.add(artifact("java.class:AlphaTwo", "java.class", "module", "AlphaTwo",
                "org.example.AlphaTwo", "alpha two beta payload", "src/AlphaTwo.java"));
        for (int i = 3; i <= 10; i++) {
            artifacts.add(artifact("java.class:AlphaFiller" + i, "java.class", "module", "AlphaFiller" + i,
                    "org.example.AlphaFiller" + i, "alpha filler gamma payload " + i, "src/F" + i + ".java"));
        }
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(artifacts, "gen-1");
        search.resetIdentifierProbeDocumentsMaterializedForTest();
        search.resetProbeDocumentsMaterializedForTest();

        search.searchCandidates("Alpha beta", null, null, DEFAULT_CONTROLS);

        assertThat(search.probeDocumentsMaterializedForTest()).isEqualTo(2);
        // No name holds both "alpha" and "beta": the per-token shape loaded all ten here.
        assertThat(search.identifierProbeDocumentsMaterializedForTest()).isZero();
    }
}
