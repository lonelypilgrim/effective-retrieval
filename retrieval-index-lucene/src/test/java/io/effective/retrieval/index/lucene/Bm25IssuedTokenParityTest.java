package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.TermQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-017 / SC-005, T060): {@code matchedTokens} equals the {@code Term} set of the
 * executed BM25 query — in both directions, in both modes.
 *
 * <p>Both directions matter and they fail differently. A missing token means the response
 * under-reports what drove the match, so an agent narrowing its query removes the wrong term. An
 * EXTRA token means the response names something no clause was built for, so the agent narrows to a
 * term that cannot match and concludes the corpus is empty. Only set equality rules out both.
 */
class Bm25IssuedTokenParityTest {

    private static final List<String> QUERIES = List.of(
            "ContainerSearchService", "container search", "findByUserId",
            "transfer.execution.enabled", "TRANSFER_EXECUTE", "XMLHttpRequest", "aValue");

    private static Set<String> executedTerms(LuceneArtifactSearch search, String query) throws IOException {
        BooleanQuery executed = LuceneArtifactSearch.buildBm25FieldQuery(
                List.copyOf(search.issuedBm25Tokens(query)), SearchSettings.FieldWeights.DEFAULT);
        Set<String> terms = new LinkedHashSet<>();
        for (BooleanClause clause : executed.clauses()) {
            Term term = ((TermQuery) ((BoostQuery) clause.query()).getQuery()).getTerm();
            terms.add(term.text());
        }
        return terms;
    }

    private static Set<String> advertisedTokens(LuceneArtifactSearch search, String query) {
        List<RankedResult> bm25 = search.search(query, null, null, DEFAULT_CONTROLS).stream()
                .filter(row -> row.matchPhase() == MatchPhase.BM25)
                .toList();
        Set<String> advertised = new LinkedHashSet<>();
        for (RankedResult row : bm25) {
            advertised.addAll(row.matchedTokens());
        }
        return advertised;
    }

    @Test
    void matchedTokensEqualsTheExecutedTermSetInIdentifierAwareMode() throws IOException {
        LuceneArtifactSearch search = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        for (String query : QUERIES) {
            Set<String> advertised = advertisedTokens(search, query);
            if (advertised.isEmpty()) {
                continue; // no BM25 row for this query on this corpus; nothing was advertised
            }
            assertThat(advertised)
                    .as("matchedTokens for '%s' must equal the executed Term set, both directions", query)
                    .isEqualTo(executedTerms(search, query));
        }
    }

    @Test
    void matchedTokensEqualsTheExecutedTermSetInLegacyMode() throws IOException {
        LuceneArtifactSearch search = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);

        for (String query : QUERIES) {
            Set<String> advertised = advertisedTokens(search, query);
            if (advertised.isEmpty()) {
                continue;
            }
            assertThat(advertised)
                    .as("matchedTokens for '%s' must equal the executed Term set, both directions", query)
                    .isEqualTo(executedTerms(search, query));
        }
    }

    /**
     * The loops above skip queries with no BM25 row, so this proves at least one query really is
     * compared. Without it, a change that emptied every BM25 result would turn both tests green.
     */
    @Test
    void atLeastOneQueryActuallyProducesAdvertisedTokensInEachMode() {
        assertThat(advertisedTokens(
                TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE), "container search"))
                .isNotEmpty();
        assertThat(advertisedTokens(
                TokenizationFixtures.searcherFor(TokenizationMode.LEGACY), "ContainerSearchService"))
                .isNotEmpty();
    }

    /**
     * FR-007's discriminator. {@code aValue} emits the one-character constituent {@code a}, which must
     * never be issued. Stated as its own cell because the equality above cannot detect it: if both
     * sides kept {@code a}, they would still be equal — the two grow together, which is exactly the
     * false green the plan gate identified.
     */
    @Test
    void theOneCharacterConstituentIsNeitherIssuedNorAdvertisedInEitherMode() throws IOException {
        for (TokenizationMode mode : TokenizationMode.values()) {
            LuceneArtifactSearch search = TokenizationFixtures.searcherFor(mode);

            assertThat(search.issuedBm25Tokens("aValue"))
                    .as("%s must not issue the one-character constituent", mode)
                    .doesNotContain("a");
            assertThat(executedTerms(search, "aValue")).doesNotContain("a");
            assertThat(advertisedTokens(search, "aValue")).doesNotContain("a");
        }
    }
}
