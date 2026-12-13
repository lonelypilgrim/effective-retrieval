package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (SC-002 / SC-002a, T030-T032): the capability the shipped surface documents and cannot
 * do — a natural-language word reaching the code it names.
 *
 * <p>Every assertion here pins {@link MatchPhase#BM25}, not merely that a result came back. That is
 * not belt-and-braces: feature 066's affix PROBE path answers camelCase queries on artifact NAMES
 * without touching an analyzer, so a row arriving at PROBE would satisfy a "returns something" check
 * under both modes and prove nothing about tokenization. The fixtures
 * ({@link TokenizationFixtures}) are built so no probe word appears in any artifact's name, and the
 * phase assertion is what enforces that the fixture rule was not quietly broken later.
 */
class IdentifierAwareBm25ReachabilityTest {

    private static List<RankedResult> search(LuceneArtifactSearch search, String query) {
        return search.search(query, null, null, DEFAULT_CONTROLS);
    }

    private static List<RankedResult> bm25Rows(LuceneArtifactSearch search, String query) {
        return search(search, query).stream().filter(r -> r.matchPhase() == MatchPhase.BM25).toList();
    }

    /**
     * SC-002, first half. Each of the eight words that return zero results on ER's own corpus today
     * must reach its artifact once the body is split — and must reach it at BM25.
     */
    @Test
    void eachOfTheEightZeroHitWordsBecomesReachableAtBm25() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        for (Map.Entry<String, String> probe : TokenizationFixtures.ZERO_HIT_PROBE_WORDS.entrySet()) {
            String word = probe.getKey();
            String carrier = TokenizationFixtures.carrierIdFor(word);
            assertThat(search(legacy, word))
                    .as("legacy must return nothing for '%s' — the body holds '%s' undivided",
                            word, probe.getValue())
                    .isEmpty();
            assertThat(bm25Rows(aware, word))
                    .as("identifier-aware must reach '%s' at BM25 via the split body", word)
                    .extracting(RankedResult::artifactId)
                    .contains(carrier);
        }
    }

    /**
     * SC-002, the half that was specified and never asserted. The other five words —
     * {@code index}, {@code artifact}, {@code resolve}, {@code coverage}, {@code expand} — already
     * return results under legacy, so the criterion for them is <b>non-decreasing</b>, not lift.
     *
     * <p>This is the direction a naive reading of the feature would get wrong. It is entirely
     * possible to split identifiers and LOSE a word that already worked: if the chain dropped the
     * undivided original (it does not — {@code PRESERVE_ORIGINAL}), a bare {@code Index} carrier
     * would still match while every compound one changed shape, and a whole-token query could fall
     * off. Nothing else in this suite would notice, because every other probe word starts at zero and
     * a zero that stays zero is indistinguishable from a word that was never reachable.
     *
     * <p>Asserted as {@code >=} per SC-002, with the strict gain reported separately so the fixture
     * cannot silently decay into "both counts are 1".
     */
    /**
     * A guard on the FIXTURES, not on the product. Every carrier identifier in this corpus must
     * decompose to exactly the probe word it was added for and to no other probe word — because a
     * carrier that happens to contain a second one silently widens that word's row set, and the
     * oracles here pin EXACT sets.
     *
     * <p>This is not defensive padding; it is a regression test for a mistake already made. The first
     * five non-decreasing carriers included {@code ArtifactSearchDocument} (holds {@code search}) and
     * {@code ResolveCandidateRanker} (holds {@code ranker}), and both turned unrelated exact-set
     * oracles red. Those oracles were correct and the fixture words were careless — but the failure
     * pointed at the *victim* tests, not at the cause, which is what makes this cheap check worth its
     * lines: it fails in the file the mistake is actually in.
     */
    @Test
    void noCarrierIdentifierSmugglesInAnotherProbeWord() {
        List<String> reserved = new java.util.ArrayList<>(TokenizationFixtures.ZERO_HIT_PROBE_WORDS.keySet());
        reserved.add(TokenizationFixtures.NO_LIFT_CONTROL_WORD);
        reserved.add("ranker");
        reserved.add("container");
        reserved.add("service");

        TokenizationFixtures.NON_DECREASING_PROBE_WORDS.forEach((word, carriers) ->
                carriers.forEach(identifier -> {
                    String lower = identifier.toLowerCase(java.util.Locale.ROOT);
                    for (String other : reserved) {
                        assertThat(lower)
                                .as("carrier '%s' (added for probe word '%s') must not contain the "
                                        + "unrelated probe word '%s' — it would widen that word's "
                                        + "exact row set in another oracle", identifier, word, other)
                                .doesNotContain(other);
                    }
                }));
    }

    @Test
    void theFiveNonDecreasingWordsNeverLoseGroundAndInFactGain() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        for (Map.Entry<String, List<String>> probe
                : TokenizationFixtures.NON_DECREASING_PROBE_WORDS.entrySet()) {
            String word = probe.getKey();
            int legacyHits = search(legacy, word).size();
            int awareHits = search(aware, word).size();

            assertThat(legacyHits)
                    .as("the fixture must make '%s' non-zero under LEGACY (bare carrier '%s'), or the "
                            + "non-decreasing assertion below is vacuous", word, probe.getValue().get(0))
                    .isGreaterThan(0);
            assertThat(awareHits)
                    .as("SC-002: '%s' must not lose ground under identifier-aware", word)
                    .isGreaterThanOrEqualTo(legacyHits);
            assertThat(awareHits)
                    .as("and the compound carrier '%s' should make it strictly gain, which is what "
                            + "shows the fixture still discriminates", probe.getValue().get(1))
                    .isGreaterThan(legacyHits);
        }
    }

    /**
     * The exact row set for one probe word, pinned rather than left to {@code contains}. {@code search}
     * legitimately reaches TWO fixtures — {@code LuceneArtifactSearch} and {@code ContainerSearchService}
     * both decompose to it — and that co-reach is the ordinary consequence of splitting, not a defect.
     * Pinning it here keeps the loop above honest about being a {@code contains} check: the loop proves
     * each carrier is reachable, and this proves nothing unexpected joined it.
     */
    @Test
    void aProbeWordReachesEveryFixtureWhoseIdentifierDecomposesToIt() {
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(bm25Rows(aware, "search"))
                .extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.class:com.acme.Widget", "java.class:com.acme.Tundra");
    }

    /**
     * SC-002's declared no-lift control. {@code ranking} measured 0 in both columns on ER's own names,
     * and it must stay 0 here — including against the deliberate near miss {@code MemberQueryRanker},
     * which yields {@code ranker}. A control that starts passing is a control that has stopped
     * calibrating the probe table.
     */
    @Test
    void theNoLiftControlWordStaysAtZeroUnderBothModes() {
        assertThat(search(TokenizationFixtures.searcherFor(TokenizationMode.LEGACY),
                TokenizationFixtures.NO_LIFT_CONTROL_WORD)).isEmpty();
        assertThat(search(TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE),
                TokenizationFixtures.NO_LIFT_CONTROL_WORD)).isEmpty();
    }

    /** The near miss itself: {@code ranker} IS reachable, which is why {@code ranking} staying 0 means something. */
    @Test
    void theAdjacentWordRankerIsReachableWhileRankingIsNot() {
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(bm25Rows(aware, "ranker")).hasSize(1);
        assertThat(search(aware, "ranking")).isEmpty();
    }

    /**
     * SC-002's second half. Splitting must ADD reach, never trade it: the undivided identifier is
     * still a term because the chain preserves the original.
     */
    @Test
    void theUndividedIdentifierStillMatchesInIdentifierAwareMode() {
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(bm25Rows(aware, "ContainerSearchService"))
                .extracting(RankedResult::artifactId)
                .first().isEqualTo("java.class:com.acme.Tundra");
    }

    /** US1 acceptance scenario 3 — a dotted config key (FR-029 class 3), on its own fixture. */
    @Test
    void aDottedConfigKeyDecomposesAndStillMatchesUndivided() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        // A segment of the key is unreachable today: the body holds `transfer.execution.enabled` whole.
        assertThat(search(legacy, "execution")).isEmpty();
        assertThat(bm25Rows(aware, "execution"))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Vellum");

        // The undivided key still matches, and still ranks first.
        assertThat(bm25Rows(aware, "transfer.execution.enabled"))
                .extracting(RankedResult::artifactId)
                .first().isEqualTo("java.class:com.acme.Vellum");
    }

    /**
     * <b>The predicted precision effect, asserted rather than hidden.</b> Querying the whole dotted key
     * now also returns {@code Zephyr}, whose body carries {@code TRANSFER_EXECUTE} — the two share the
     * decomposed part {@code transfer}. This is the mechanism by which identifier-aware mode can LOSE
     * precision, named in advance in research.md §6 and measured by Gate B.
     *
     * <p>It is asserted here, at rank 2 with a much lower score, so the behaviour is a recorded
     * property of the design rather than a surprise found later on a corpus. Nothing in this feature
     * suppresses it: doing so would be a second, unmeasured change riding inside the A/B.
     */
    @Test
    void aSharedDecomposedPartCoMatchesAnUnrelatedArtifactAtALowerRank() {
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        List<RankedResult> rows = bm25Rows(aware, "transfer.execution.enabled");

        assertThat(rows).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Vellum", "java.class:com.acme.Zephyr");
        assertThat(rows.get(0).score()).isGreaterThan(rows.get(1).score() * 3.0);
    }

    /** US1 acceptance scenario 4 — a SCREAMING_CASE constant (FR-029 class 4), on its own fixture. */
    @Test
    void aScreamingCaseConstantDecomposesAndStillMatchesUndivided() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        // The undivided constant matches under BOTH modes — legacy holds `transfer_execute` as one
        // term and the query analyzes to that same term. Splitting ADDS the parts; it does not
        // create the whole, and asserting legacy-empty here would have been simply false.
        assertThat(bm25Rows(legacy, "TRANSFER_EXECUTE"))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Zephyr");
        assertThat(bm25Rows(aware, "TRANSFER_EXECUTE"))
                .extracting(RankedResult::artifactId)
                .first().isEqualTo("java.class:com.acme.Zephyr");

        // What legacy CANNOT do is reach a part of the constant.
        assertThat(search(legacy, "execute")).isEmpty();
        assertThat(bm25Rows(aware, "execute"))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Zephyr");
    }

    /**
     * <b>SC-002a — the only oracle FR-003 has.</b>
     *
     * <p>Every assertion above passes with the query side left on stock analysis: {@code preserveOriginal}
     * means a single-word query is one token under either analyzer, so it starts matching the moment
     * the INDEX splits. This was not a theoretical worry — it was observed on a running build before
     * the query branch existed (research.md §10b).
     *
     * <p>A camelCase QUERY is what separates them: only a query-side chain turns {@code findByUserId}
     * into four issued terms. Asserted on the issued set directly rather than on results, because a
     * result count cannot distinguish "matched by the original" from "matched by the parts".
     */
    @Test
    void aCamelCaseQueryIssuesItsPartsAsBm25TermsOnlyInIdentifierAwareMode() throws IOException {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(aware.issuedBm25Tokens("findByUserId"))
                .containsExactly("findbyuserid", "find", "by", "user", "id");

        // Legacy DOES produce the same parts here — but through CamelCaseTokenExpander, against an
        // index that holds none of them. That is the defect: the parts are issued and match nothing.
        assertThat(legacy.issuedBm25Tokens("findByUserId"))
                .containsExactly("findbyuserid", "find", "by", "user", "id");
        assertThat(search(legacy, "user")).isEmpty();
    }

    /**
     * The same point stated as reach: a multi-part query word matches in identifier-aware mode and not
     * in legacy, even though legacy issues the identical token list. Issuing a term is not the same as
     * the index holding it, which is the whole thesis of this feature in one assertion.
     */
    @Test
    void legacyIssuesPartsThatMatchNothingWhileIdentifierAwareIssuesPartsThatMatch() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(
                TokenizationMode.LEGACY, List.of(
                        TokenizationFixtures.bodyCarrying("Widget", "findByUserId")));
        LuceneArtifactSearch aware = TokenizationFixtures.searcherFor(
                TokenizationMode.IDENTIFIER_AWARE, List.of(
                        TokenizationFixtures.bodyCarrying("Widget", "findByUserId")));

        assertThat(search(legacy, "user")).isEmpty();
        assertThat(bm25Rows(aware, "user"))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Widget");
    }
}
