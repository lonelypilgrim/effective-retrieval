package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.runtime.service.search.VerboseQueryGuard;
import org.junit.jupiter.api.Test;

/**
 * Feature 393 (T005 / T007, FR-002 / FR-003 / FR-004a): the fallback's two-step order, at the exact
 * boundary where it changes behaviour.
 *
 * <p>The spec gate's Critical was that re-anchoring EVERY empty-assemble fallback would change the
 * executed bytes of the class that already works. The pair below is what makes the scoping
 * observable rather than promised: two inputs differing only in the length of their leading
 * non-searchable run — 499 versus 500 code points, identical trailing body — must take different
 * paths and produce different, exactly-stated text.
 *
 * <p>Every expected value here is written as a literal derived from the INPUT, never recomputed with
 * the production algorithm, so the assertions cannot agree with a wrong implementation.
 */
class QueryGuardFallbackAnchorTest {

    private static final String BODY = QueryGuardPassThroughFixture.identifierBlindBody();

    /** 498 dashes plus the newline: a leading non-searchable run of exactly 499 code points. */
    private static final String RUN_499 = QueryGuardPassThroughFixture.leadingRun("-", 498, BODY);

    /** 499 dashes plus the newline: exactly 500, one code point past what the window can survive. */
    private static final String RUN_500 = QueryGuardPassThroughFixture.leadingRun("-", 499, BODY);

    @Test
    void aLeadingRunOf499KeepsTodaysLeadingWindow() {
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(RUN_499, "auto");

        // Branch: the fallback's FIRST step. The window reaches two characters into the body, so it
        // holds something searchable and stands unchanged -- this is the byte-identity obligation.
        assertThat(outcome.reduction()).as("499 reduces today and must keep reducing").isNotNull();
        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
        // 498 rule characters + the newline + the body's first letter = exactly BLANK_FALLBACK.
        assertThat(outcome.reduction().executedQuery()).isEqualTo("-".repeat(498) + "\n" + "h");
        assertThat(outcome.reduction().extractedTermCount()).isZero();
        assertThat(outcome.reduction().originalLength())
                .isEqualTo(QueryGuardPassThroughFixture.codePoints(RUN_499));
    }

    @Test
    void aLeadingRunOf500ReAnchorsAtTheFirstSearchableCodePoint() {
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(RUN_500, "auto");

        // Branch: the fallback's SECOND step. One code point more of rule and the window holds
        // nothing searchable, so it re-anchors on the body's first letter.
        assertThat(outcome.reduction()).as("500 fails open on the pre-feature tree").isNotNull();
        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
        assertThat(outcome.reduction().executedQuery())
                .as("the window begins at the body's first letter and runs BLANK_FALLBACK code points")
                .isEqualTo(BODY.substring(0, QueryGuardBounds.BLANK_FALLBACK));
        assertThat(outcome.reduction().extractedTermCount()).isZero();
        assertThat(outcome.reduction().originalLength())
                .isEqualTo(QueryGuardPassThroughFixture.codePoints(RUN_500));
    }

    /**
     * A fixture-integrity check, green on both trees by design — it asserts that the pair is really a
     * pair, not that the feature works. Named here so it is not read as a guard.
     */
    @Test
    void thePairDiffersOnlyByOneCodePointOfInputAndYetTakesDifferentPaths() {
        // The pair is worthless unless the two inputs really are one code point apart, and unless
        // the two executed texts really do differ. Both are asserted rather than assumed.
        assertThat(QueryGuardPassThroughFixture.codePoints(RUN_500))
                .isEqualTo(QueryGuardPassThroughFixture.codePoints(RUN_499) + 1);
        assertThat(VerboseQueryGuard.apply(RUN_500, "auto").executedQuery())
                .isNotEqualTo(VerboseQueryGuard.apply(RUN_499, "auto").executedQuery());
    }

    @Test
    void theRowsOwnReproducerIsBoundedAndKeepsSomethingSearchable() {
        String reproducer = QueryGuardPassThroughFixture.rowReproducer();
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(reproducer, "auto");

        assertThat(outcome.reduction()).as("ROADMAP #296's demonstrated input").isNotNull();
        assertThat(outcome.reduction().executedQuery())
                .isEqualTo(BODY.substring(0, QueryGuardBounds.BLANK_FALLBACK));
        assertThat(outcome.reduction().originalLength())
                .isEqualTo(QueryGuardPassThroughFixture.codePoints(reproducer));
        assertThat(QueryGuardPassThroughFixture.codePoints(reproducer))
                .as("pinned exactly: the spec published 2,231 for a paste it did not commit, and the "
                        + "committed one is 2,259 — a figure nobody could check is worse than a "
                        + "figure that is merely large")
                .isEqualTo(2_259);
    }

    @Test
    void aSingleLetterAtTheEndOfAHugePasteIsWhatGetsExecuted() {
        String query = QueryGuardPassThroughFixture.anchored().get("singleLetterAtTheVeryEnd");
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");

        // Branch: the fallback's second step, at its extreme. A one-code-point executed query looks
        // like the "guaranteed blank-out" feature 384 removed, and it is the opposite: 384's defect
        // discarded searchable content that the caller HAD sent, while here one letter is the whole
        // of what they sent. Executing the leading rule instead would search for nothing at all.
        assertThat(outcome.reduction()).isNotNull();
        assertThat(outcome.reduction().executedQuery()).isEqualTo("a");
        assertThat(outcome.reduction().originalLength()).isEqualTo(QueryGuardBounds.CEILING);
        assertThat(outcome.reduction().extractedTermCount()).isZero();
    }

    @Test
    void aNullQueryIsPassedThroughOnEveryMode() {
        // Nothing else covers this: the pre-existing suite passes null only as the MODE. It matters
        // because step 1's null check is the reason deleting that line NPEs rather than merely
        // costing extraction, and the sabotage sweep's row (g) turns on exactly that.
        for (String mode : new String[] {"auto", "verbatim", null, "NOT-A-MODE"}) {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(null, mode);
            assertThat(outcome.executedQuery()).as("mode=%s", mode).isNull();
            assertThat(outcome.reduction()).as("mode=%s", mode).isNull();
        }
    }

    // ------------------------------------------------------------------ T007: FR-003's pair

    @Test
    void punctuationAfterALongWhitespaceRunIsBoundedAndReported() {
        String query = QueryGuardPassThroughFixture.noAnchor().get("whitespaceThenPunctuation");
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");

        // Branch: the fallback with NO anchor. cap() strips the leading whitespace before it bounds,
        // which is what makes the window non-blank and therefore reportable at all.
        assertThat(outcome.reduction()).as("not blank on isBlank(), so nothing else owns it").isNotNull();
        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
        assertThat(outcome.reduction().executedQuery()).isEqualTo("-".repeat(300));
        assertThat(outcome.reduction().executedQuery()).isNotBlank();
        assertThat(outcome.reduction().extractedTermCount()).isZero();
    }

    @Test
    void theSameLengthOfSpacesAloneStaysWithTheEmptyQueryOwner() {
        String query = " ".repeat(QueryGuardBounds.OUTPUT_CAP + 500);
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");

        // Branch: step 1. Blank on the SAME predicate search.empty_query_no_enumeration uses, so it
        // goes to the path that actually claims it -- and QueryReduction could not carry it anyway.
        assertThat(query.isBlank()).isTrue();
        assertThat(outcome.reduction()).as("a blank executed query is not a thing this record can hold").isNull();
        assertThat(outcome.executedQuery()).isEqualTo(query);
    }

    @Test
    void thePunctuationAndSpacesArmsDifferInWhichBranchTheyTake() {
        // Stated because the two look alike: both are over-threshold, both hold no letter or digit,
        // and only one of them is blank. A reader who assumed they behave the same would be wrong,
        // and a test that did not say so would not have checked (TQ-006).
        String punctuation = QueryGuardPassThroughFixture.noAnchor().get("whitespaceThenPunctuation");
        String spaces = " ".repeat(QueryGuardBounds.OUTPUT_CAP + 500);
        assertThat(punctuation.isBlank()).isFalse();
        assertThat(spaces.isBlank()).isTrue();
        assertThat(VerboseQueryGuard.apply(punctuation, "auto").reduction()).isNotNull();
        assertThat(VerboseQueryGuard.apply(spaces, "auto").reduction()).isNull();
    }
}
