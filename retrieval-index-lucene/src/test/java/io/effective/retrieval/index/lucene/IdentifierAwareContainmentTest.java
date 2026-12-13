package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-021/FR-022, T036): the containment that makes this change safe.
 *
 * <p>Splitting is a documented hazard for exact code-entity lookup — the one exhaustive published
 * ablation found camelCase splitting absent from the optimum in 3 of 4 subjects, because splitting a
 * query that carries an exact entity changes the entity. ER is safe from that only because the
 * identity lanes never touch the analyzer: EXACT and PROBE query keyword fields, CONTENT queries
 * {@code contentTokenNormalized}, and every filter resolves against un-analyzed values or the stock
 * {@code searchableText}. This class is what keeps that true.
 *
 * <p><b>Every fixture identifier here splits.</b> An identifier that does not split is identical
 * under both modes by construction, so a containment test built on one would assert nothing at all.
 */
class IdentifierAwareContainmentTest {

    /** Artifacts whose names AND bodies decompose, so any leak of the chain into an identity lane shows. */
    private static List<Artifact> splitSensitiveCorpus() {
        return List.of(
                LuceneArtifactSearchFixtures.artifact(
                        "java.class:com.acme.ContainerSearchService", "java.class", "core",
                        "ContainerSearchService", "com.acme.ContainerSearchService",
                        "java.class:com.acme.ContainerSearchService java.class ContainerSearchService "
                                + "com.acme.ContainerSearchService findByUserId",
                        "src/main/java/com/acme/ContainerSearchService.java"),
                LuceneArtifactSearchFixtures.artifact(
                        "java.method:com.acme.Repo#findByUserId", "java.method", "core",
                        "findByUserId", "com.acme.Repo#findByUserId",
                        "java.method:com.acme.Repo#findByUserId java.method findByUserId "
                                + "com.acme.Repo#findByUserId transfer.execution.enabled",
                        "src/main/java/com/acme/Repo.java"),
                LuceneArtifactSearchFixtures.artifact(
                        "config.property:transfer.execution.enabled", "config.property", "conf",
                        "transfer.execution.enabled", "transfer.execution.enabled",
                        "config.property:transfer.execution.enabled config.property "
                                + "transfer.execution.enabled TRANSFER_EXECUTE",
                        "src/main/resources/app.properties"));
    }

    private static final List<String> SPLIT_SENSITIVE_QUERIES = List.of(
            "ContainerSearchService", "findByUserId", "transfer.execution.enabled",
            "com.acme.ContainerSearchService", "java.class:com.acme.ContainerSearchService");

    private LuceneArtifactSearch legacy() {
        return TokenizationFixtures.searcherFor(TokenizationMode.LEGACY, splitSensitiveCorpus());
    }

    private LuceneArtifactSearch aware() {
        return TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE, splitSensitiveCorpus());
    }

    /** id, rank, phase and matched fields — the four things a caller reads to decide what a row IS. */
    private static String identity(RankedResult row) {
        return row.artifactId() + "|" + row.rank() + "|" + row.matchPhase() + "|" + row.matchedFields();
    }

    private static List<String> nonBm25Identities(LuceneArtifactSearch search, String query) {
        return search.search(query, null, null, DEFAULT_CONTROLS).stream()
                .filter(row -> row.matchPhase() != MatchPhase.BM25)
                .map(IdentifierAwareContainmentTest::identity)
                .toList();
    }

    /**
     * FR-021. Only the BM25 tier may move. Every EXACT / PROBE / CONTENT row must be identical across
     * modes — id, rank, phase and matched fields — for split-sensitive queries.
     */
    @Test
    void everyNonBm25RowIsIdenticalAcrossModes() {
        LuceneArtifactSearch legacy = legacy();
        LuceneArtifactSearch aware = aware();

        for (String query : SPLIT_SENSITIVE_QUERIES) {
            assertThat(nonBm25Identities(aware, query))
                    .as("non-BM25 rows for '%s' must not move", query)
                    .isEqualTo(nonBm25Identities(legacy, query));
        }
    }

    /**
     * The assertion above would be vacuously true if no query reached a non-BM25 phase at all. This
     * proves the identity lanes actually fire on this corpus, so the comparison has content.
     */
    @Test
    void theIdentityLanesActuallyFireOnThisCorpusSoTheComparisonIsNotVacuous() {
        // The name reaches PROBE (feature 066's affix/domain-core ladder), the full artifact id reaches
        // EXACT. Both lanes are exercised, so the cross-mode comparison above is comparing real rows
        // rather than two empty lists.
        assertThat(aware().search("ContainerSearchService", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::matchPhase)
                .contains(MatchPhase.PROBE);
        assertThat(aware().search("java.class:com.acme.ContainerSearchService", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::matchPhase)
                .contains(MatchPhase.EXACT);
        assertThat(nonBm25Identities(aware(), "ContainerSearchService")).isNotEmpty();
        assertThat(nonBm25Identities(aware(), "java.class:com.acme.ContainerSearchService")).isNotEmpty();
    }

    /** FR-021: {@code resolve_symbol} candidate ids must not move — it reads keyword fields only. */
    @Test
    void resolveSymbolCandidateIdsAreIdenticalAcrossModes() {
        for (String simpleName : List.of("ContainerSearchService", "findByUserId")) {
            assertThat(ids(aware().resolveSymbolCandidates(simpleName, null, null, null)))
                    .as("resolve_symbol candidates for '%s'", simpleName)
                    .isEqualTo(ids(legacy().resolveSymbolCandidates(simpleName, null, null, null)));
        }
    }

    private static List<String> ids(ResolveSymbolCandidateHits hits) {
        return hits.candidates().stream().map(ResolveCandidate::id).sorted().toList();
    }

    /**
     * FR-022 — the {@code tokens} required-token filter. Its clauses are {@code searchableText} terms,
     * and {@code searchableText} is deliberately absent from the identifier chain's field set. If it
     * were ever routed through the chain, the filtered set here would move AND feature 314's
     * probe-predicate equivalence would leak at the same moment.
     */
    @Test
    void theRequiredTokenFilterSelectsTheIdenticalIdSetAcrossModes() {
        for (String token : List.of("containersearchservice", "findbyuserid", "java.class")) {
            RetrievalControls controls = DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                    Set.of(), Set.of(), Set.of(token), Set.of(), TestScope.ANY, Set.of()));

            assertThat(idsFor(aware(), "ContainerSearchService", controls))
                    .as("tokens filter '%s'", token)
                    .isEqualTo(idsFor(legacy(), "ContainerSearchService", controls));
        }
    }

    /**
     * FR-022's discriminator, and the reason the test above is not sufficient on its own.
     *
     * <p>{@link #theRequiredTokenFilterSelectsTheIdenticalIdSetAcrossModes} filters on WHOLE stock
     * terms and compares only non-BM25 rows. Both choices blind it to the leak it exists to catch: if
     * the identifier chain were ever routed onto {@code searchableText}, the filter's text clause
     * would begin resolving PART tokens, and the first place that shows up is BM25 membership — which
     * that test discards.
     *
     * <p><b>What a part token actually does here, verified rather than assumed.</b> A part like
     * {@code container} DOES select rows, in both modes — and not through the analyzed field.
     * {@code identifierTokenClause} is a three-clause disjunction: an AND of analyzer terms over
     * {@code searchableText}, plus two SUBSTRING wildcards ({@code *container*}) over the lowercased
     * identifier KEYWORD fields. The keyword fields are un-analyzed under both modes, so the wildcard
     * matches {@code containersearchservice} either way. That is precisely why FR-022 holds: the half
     * of this filter that could move is the {@code searchableText} half, and that field is deliberately
     * outside the chain.
     *
     * <p>So the invariant is cross-mode IDENTITY, not emptiness — an earlier version of this test
     * asserted emptiness and was simply wrong about the mechanism. If the chain ever reached
     * {@code searchableText}, the identifier-aware arm would gain rows the legacy arm does not have
     * and this equality breaks. Compared INCLUDING BM25 rows, which is the half the sibling test drops.
     */
    @Test
    void aRequiredTokenFilterOnAPartSelectsTheIdenticalIdSetIncludingBm25Rows() {
        for (String part : List.of("container", "search", "user", "execution")) {
            RetrievalControls controls = DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                    Set.of(), Set.of(), Set.of(part), Set.of(), TestScope.ANY, Set.of()));

            assertThat(allIdsFor(aware(), "ContainerSearchService", controls))
                    .as("tokens filter on the PART '%s' must select identically in both modes, BM25 "
                            + "rows included — a divergence here IS the searchableText leak", part)
                    .isEqualTo(allIdsFor(legacy(), "ContainerSearchService", controls));
        }
    }

    /**
     * And the comparison above is not vacuous: at least one part token must actually select something,
     * or the loop would be comparing two empty lists and would pass with the filter disconnected.
     */
    @Test
    void thePartTokenFilterComparisonSelectsRealRowsSoItIsNotComparingTwoEmptyLists() {
        RetrievalControls controls = DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of("container"), Set.of(), TestScope.ANY, Set.of()));

        assertThat(allIdsFor(legacy(), "ContainerSearchService", controls))
                .as("the substring clause over the un-analyzed keyword fields matches under legacy too")
                .contains("java.class:com.acme.ContainerSearchService");
    }

    /**
     * The same comparison the sibling helper makes, but WITHOUT dropping BM25 rows. Kept separate so
     * the existing cells keep their (deliberate) non-BM25 scope — FR-021 allows BM25 membership to
     * differ between modes for a plain query, which is why they filter it out. A required-token
     * filter is different: it is a containment claim, and it must hold on every row.
     */
    private static List<String> allIdsFor(LuceneArtifactSearch search, String query,
            RetrievalControls controls) {
        return search.search(query, null, null, controls).stream()
                .map(RankedResult::artifactId)
                .sorted()
                .toList();
    }

    /** FR-022 for the remaining structured filters, each of which reads un-analyzed values. */
    @Test
    void everyStructuredFilterSelectsTheIdenticalIdSetAcrossModes() {
        List<RetrievalControls> filters = List.of(
                DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                        Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of())),
                DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                        Set.of(), Set.of("test-fixture"), Set.of(), Set.of(), TestScope.ANY, Set.of())),
                DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                        Set.of(), Set.of(), Set.of(), Set.of("findbyuserid"), TestScope.ANY, Set.of())),
                DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                        Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/main/java/**"))),
                DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                        Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of())));

        for (RetrievalControls controls : filters) {
            for (String query : SPLIT_SENSITIVE_QUERIES) {
                assertThat(idsFor(aware(), query, controls))
                        .as("filter %s on '%s'", controls.queryFilters(), query)
                        .isEqualTo(idsFor(legacy(), query, controls));
            }
        }
    }

    private static List<String> idsFor(LuceneArtifactSearch search, String query, RetrievalControls controls) {
        return search.search(query, null, null, controls).stream()
                .filter(row -> row.matchPhase() != MatchPhase.BM25)
                .map(RankedResult::artifactId)
                .sorted()
                .toList();
    }

    /** The positional kind filter, which predates {@link QueryFilters} and takes a different path. */
    @Test
    void thePositionalKindFilterSelectsTheIdenticalIdSetAcrossModes() {
        Function<LuceneArtifactSearch, List<String>> run = search ->
                search.search("ContainerSearchService", "java.class", null, DEFAULT_CONTROLS).stream()
                        .filter(row -> row.matchPhase() != MatchPhase.BM25)
                        .map(RankedResult::artifactId)
                        .sorted()
                        .toList();

        assertThat(run.apply(aware())).isEqualTo(run.apply(legacy()));
    }
}
