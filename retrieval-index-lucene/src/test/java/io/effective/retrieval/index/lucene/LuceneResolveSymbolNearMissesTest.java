package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 US2 (FR-006) — the bounded fuzzy name read behind {@code resolve_symbol}'s
 * "did you mean".
 *
 * <p>The declared metric is <b>Damerau-Levenshtein with transpositions, maxEdits = 2</b>, as
 * computed by Lucene's {@code FuzzyQuery}. That is deliberately <em>not</em> the plain Levenshtein
 * used by the CLI's {@code Suggestions}, and the difference is observable on exactly the typo class
 * agents make most: a transposition costs 1 here and 2 there. The two directions are pinned below so
 * the shipped metric can never drift from the documented one.
 */
class LuceneResolveSymbolNearMissesTest {

    private LuceneArtifactSearch lucene;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:org.example.OrderService", "java.class", "OrderService",
                        "org.example.OrderService"),
                artifact("java.class:org.example.OrderServiceImpl", "java.class", "OrderServiceImpl",
                        "org.example.OrderServiceImpl"),
                artifact("java.class:org.example.PaymentService", "java.class", "PaymentService",
                        "org.example.PaymentService"),
                artifact("java.method:org.example.OrderService#placeOrder", "java.method", "placeOrder",
                        "org.example.OrderService#placeOrder")),
                "gen-1");
    }

    // --- the metric contract ------------------------------------------------------------------

    @Test
    void aTranspositionIsWithinRange_provingDamerauAndNotPlainLevenshtein() {
        // "OrderSevrice" transposes 'r' and 'v'. Damerau distance 1; plain Levenshtein distance 2.
        // Under plain Levenshtein at maxEdits=2 this would still match, so the discriminating part
        // is the REPORTED DISTANCE below, not mere membership.
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("OrderSevrice", null, 5);

        assertThat(hits).extracting(NearMissCandidate::name).contains("OrderService");
        assertThat(hits.stream().filter(h -> h.name().equals("OrderService")).findFirst())
                .get()
                .extracting(NearMissCandidate::distance)
                .as("a transposition costs 1 under Damerau; plain Levenshtein would report 2")
                .isEqualTo(1);
    }

    @Test
    void aThreeEditNameIsOutOfRange_provingTheBoundIsTwoAndNotWhateverTheAutomatonAllows() {
        // "Ordyryzervice" is > 2 edits from every indexed name.
        assertThat(lucene.resolveSymbolNearMisses("Ordyryzervice", null, 5)).isEmpty();
    }

    @Test
    void aSingleSubstitutionIsWithinRangeAtDistanceOne() {
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("OrderServics", null, 5);

        assertThat(hits).extracting(NearMissCandidate::name).contains("OrderService");
        assertThat(hits.get(0).distance()).isEqualTo(1);
    }

    @Test
    void matchingIsCaseInsensitiveBecauseTheFieldIsNormalized() {
        // NAME_NORMALIZED is trim+lowercase, so a pure case slip resolves at distance 0.
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("orderservice", null, 5);

        assertThat(hits).extracting(NearMissCandidate::name).contains("OrderService");
    }

    @Test
    void theReturnedNameIsTheStoredDisplayNameNotTheNormalizedTerm() {
        // An agent has to be able to paste the suggestion back into resolve_symbol, so the wire
        // value must be the real name, not the lowercased index term.
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("orderservice", null, 5);

        assertThat(hits).extracting(NearMissCandidate::name).contains("OrderService");
        assertThat(hits).extracting(NearMissCandidate::name).doesNotContain("orderservice");
    }

    // --- ordering and bounds ------------------------------------------------------------------

    @Test
    void candidatesAreOrderedByAscendingDistanceThenNameThenArtifactId() {
        // NOTE: "OrderServic" yields exactly one in-range hit here, so the tie arm below does not
        // execute on this fixture — the tie and artifactId legs are covered by the two dedicated
        // tests further down. This one pins the ascending-distance invariant.
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("OrderServic", null, 5);

        assertThat(hits).isNotEmpty();
        for (int i = 1; i < hits.size(); i++) {
            NearMissCandidate previous = hits.get(i - 1);
            NearMissCandidate current = hits.get(i);
            assertThat(previous.distance()).isLessThanOrEqualTo(current.distance());
            if (previous.distance() == current.distance()) {
                assertThat(previous.name().compareToIgnoreCase(current.name()))
                        .as("equal distances must break by name, then artifact id")
                        .isLessThanOrEqualTo(0);
            }
        }
    }

    @Test
    void tiesAreBrokenDeterministicallyAndRepeatRunsAgree() {
        // The query MUST be within distance 2 of several indexed names, or this asserts [] == [].
        // "Servic" — used by an earlier version — is >= 6 edits from every name in the fixture, so
        // the loop compared two empty lists five times and proved nothing.
        LuceneArtifactSearch tied = new LuceneArtifactSearch();
        tied.index(List.of(
                artifact("java.class:a.Alpha", "java.class", "Alpha", "a.Alpha"),
                artifact("java.class:b.Alpha", "java.class", "Alpha", "b.Alpha"),
                artifact("java.class:a.Alpht", "java.class", "Alpht", "a.Alpht")),
                "gen-1");

        List<NearMissCandidate> first = tied.resolveSymbolNearMisses("Alphx", null, 5);
        assertThat(first)
                .as("the fixture must produce ties, or determinism is untested")
                .hasSizeGreaterThan(1);

        for (int run = 0; run < 5; run++) {
            assertThat(tied.resolveSymbolNearMisses("Alphx", null, 5)).isEqualTo(first);
        }
    }

    @Test
    void theArtifactIdLegOfTheTotalOrderIsExercisedByTwoSameNamedArtifacts() {
        // Two artifacts share the simple name "Alpha", so distance AND name tie and only artifactId
        // can order them. Without this the id leg of the declared total order is never executed.
        LuceneArtifactSearch sameName = new LuceneArtifactSearch();
        sameName.index(List.of(
                artifact("java.class:z.Alpha", "java.class", "Alpha", "z.Alpha"),
                artifact("java.class:a.Alpha", "java.class", "Alpha", "a.Alpha")),
                "gen-1");

        List<NearMissCandidate> hits = sameName.resolveSymbolNearMisses("Alphx", null, 5);

        assertThat(hits).hasSize(2);
        assertThat(hits).extracting(NearMissCandidate::distance).containsExactly(1, 1);
        assertThat(hits).extracting(NearMissCandidate::name).containsExactly("Alpha", "Alpha");
        assertThat(hits).extracting(NearMissCandidate::artifactId)
                .as("equal distance and equal name leaves artifactId as the only ordering key")
                .containsExactly("java.class:a.Alpha", "java.class:z.Alpha");
    }

    @Test
    void theReturnCapTruncatesWhenMoreCandidatesAreInRange() {
        // Seven names each exactly one insertion from "Servic", so the cap must actually bite —
        // an assertion of "at most 5" against a fixture with 2 in-range names proves nothing.
        LuceneArtifactSearch crowded = new LuceneArtifactSearch();
        crowded.index(List.of(
                artifact("java.class:a.Servica", "java.class", "Servica", "a.Servica"),
                artifact("java.class:a.Servicb", "java.class", "Servicb", "a.Servicb"),
                artifact("java.class:a.Servicc", "java.class", "Servicc", "a.Servicc"),
                artifact("java.class:a.Servicd", "java.class", "Servicd", "a.Servicd"),
                artifact("java.class:a.Service", "java.class", "Service", "a.Service"),
                artifact("java.class:a.Servicf", "java.class", "Servicf", "a.Servicf"),
                artifact("java.class:a.Servicg", "java.class", "Servicg", "a.Servicg")),
                "gen-1");

        List<NearMissCandidate> unbounded = crowded.resolveSymbolNearMisses("Servic", null, 50);
        assertThat(unbounded)
                .as("the fixture must genuinely offer more than the cap, or the cap is untested")
                .hasSizeGreaterThan(5);

        List<NearMissCandidate> capped = crowded.resolveSymbolNearMisses("Servic", null, 5);

        assertThat(capped).hasSize(5);
        // Truncation follows the declared total order, so the kept five are the FIRST five of the
        // unbounded ordering — not an arbitrary subset chosen by Lucene score.
        assertThat(capped).isEqualTo(unbounded.subList(0, 5));
        assertThat(capped).extracting(NearMissCandidate::name)
                .containsExactly("Servica", "Servicb", "Servicc", "Servicd", "Service");
    }

    @Test
    void theReturnCapIsHonouredAtOne() {
        List<NearMissCandidate> capped = lucene.resolveSymbolNearMisses("OrderServic", null, 1);
        assertThat(capped).hasSizeLessThanOrEqualTo(1);
    }

    @Test
    void aZeroOrNegativeCapReturnsNothingRatherThanEverything() {
        assertThat(lucene.resolveSymbolNearMisses("OrderServic", null, 0)).isEmpty();
        assertThat(lucene.resolveSymbolNearMisses("OrderServic", null, -3)).isEmpty();
    }

    // --- kind narrowing -----------------------------------------------------------------------

    @Test
    void aRecognizedKindNarrowsThePopulationTheSameWayExactResolveDoes() {
        // placeOrder is a java.method; asking for java.class must not surface it.
        List<NearMissCandidate> classes = lucene.resolveSymbolNearMisses("placeOrdr", "java.class", 5);
        List<NearMissCandidate> methods = lucene.resolveSymbolNearMisses("placeOrdr", "java.method", 5);

        assertThat(classes).extracting(NearMissCandidate::name).doesNotContain("placeOrder");
        assertThat(methods).extracting(NearMissCandidate::name).contains("placeOrder");
    }

    @Test
    void aBlankKindHintDoesNotNarrow() {
        assertThat(lucene.resolveSymbolNearMisses("placeOrdr", "  ", 5))
                .extracting(NearMissCandidate::name)
                .contains("placeOrder");
    }

    // --- guards -------------------------------------------------------------------------------

    @Test
    void anEmptyOrBlankNameScansNothing() {
        assertThat(lucene.resolveSymbolNearMisses("", null, 5)).isEmpty();
        assertThat(lucene.resolveSymbolNearMisses("   ", null, 5)).isEmpty();
        assertThat(lucene.resolveSymbolNearMisses(null, null, 5)).isEmpty();
    }

    @Test
    void anAbsentIndexScansNothingRatherThanThrowing() {
        LuceneArtifactSearch empty = new LuceneArtifactSearch();

        assertThat(empty.hasIndex()).isFalse();
        assertThat(empty.resolveSymbolNearMisses("OrderService", null, 5)).isEmpty();
    }

    @Test
    void anExactlyMatchingNameIsStillReturnedAtDistanceZero() {
        // The caller (ResolveSymbolService) only asks after an exact resolve has failed, so this can
        // only happen when a kind filter excluded the exact hit. Returning it is correct and the
        // distance must be honest.
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("OrderService", null, 5);

        assertThat(hits).extracting(NearMissCandidate::name).contains("OrderService");
        assertThat(hits.get(0).distance()).isZero();
    }

    @Test
    void artifactIdIsCarriedSoAnAgentCanFollowUpWithoutASecondResolve() {
        List<NearMissCandidate> hits = lucene.resolveSymbolNearMisses("OrderServics", null, 5);

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).artifactId()).isEqualTo("java.class:org.example.OrderService");
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
