package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 386 (T003, FR-002/FR-002a/FR-002b/FR-005a/FR-005b): the pure arithmetic behind the echo
 * bound, tested before the read model wires it up.
 *
 * <p>Everything here is a pure function plus one test seam, so the whole rule set is exercised
 * without a Lucene index, a corpus, or a response. What this file cannot prove is that the read
 * model calls it correctly -- that is {@code EnvelopeInBudgetNoClipTest}'s job, and the split
 * between the two is deliberate.
 */
class EnvelopeEchoBoundsTest {

    @AfterEach
    void resetSeam() {
        EnvelopeEchoBounds.enableAllForTest();
    }

    // ---------------------------------------------------------------- wireBytes

    @Test
    void wireBytesCountsJsonEscapingNotJavaCharacters() {
        // FR-005a. This is the whole reason the helper does not use String.length(): a pasted stack
        // trace is full of quotes, backslashes and newlines, and each one costs TWO bytes on the
        // wire. A character cap would under-measure exactly the input this feature exists to bound,
        // and would look correct on the camelCase fixtures while failing in production.
        assertThat(EnvelopeEchoBounds.wireBytes("abc")).isEqualTo(3);
        assertThat(EnvelopeEchoBounds.wireBytes("a\"b")).isEqualTo(4);
        assertThat(EnvelopeEchoBounds.wireBytes("a\\b")).isEqualTo(4);
        assertThat(EnvelopeEchoBounds.wireBytes("a\nb")).isEqualTo(4);
        assertThat(EnvelopeEchoBounds.wireBytes("a\tb")).isEqualTo(4);
    }

    @Test
    void wireBytesCountsUtf8Width() {
        // Non-ASCII costs more than one byte per character, and a supplementary-plane code point
        // costs twelve while occupying two Java chars -- the served mapper escapes each surrogate --
        // so length() is wrong in both directions.
        assertThat(EnvelopeEchoBounds.wireBytes("é")).isEqualTo(2);
        assertThat(EnvelopeEchoBounds.wireBytes("𝐀")).isEqualTo(12);
        assertThat("𝐀".length()).isEqualTo(2);
    }

    @Test
    void wireBytesEqualsTheBytesTheServedMapperWritesForTheStringBody() throws Exception {
        // The oracle is the serializer, not a restatement of the table: the surrogate width was once
        // derived from UTF-8 and was wrong by a factor of three, because Jackson's byte generator
        // escapes each surrogate. Two bytes are subtracted for the quotes wireBytes excludes.
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String s : List.of("abc", "a\"b\\c", "line\nnext\ttab", String.valueOf((char) 1), "é", "€",
                "𝐀", "A" + "\uD801\uDC00".repeat(45), "java.class:Ünïcødé\uD83D\uDE00x",
                // lone and mis-ordered surrogates: the byte generator escapes each one on its own
                "x\uD801", "\uDC00y", "\uD801\uD801", "\uDC00\uD801")) {
            assertThat(EnvelopeEchoBounds.wireBytes(s)).as(s).isEqualTo(json.writeValueAsBytes(s).length - 2);
        }
    }

    @Test
    void controlCharactersCostTheirFullEscapeWidth() {
        // U+0001 has no short escape, so JSON spells it as a six-character \\u0001 sequence. Built
        // from a char value rather than pasted, so the source file stays free of raw control bytes.
        assertThat(EnvelopeEchoBounds.wireBytes(String.valueOf((char) 1))).isEqualTo(6);
    }

    // ---------------------------------------------------------------- effectiveBudget

    @Test
    void effectiveBudgetTakesTheSmallerOfTheAbsoluteCapAndWhatIsLeftOfThePage() {
        // FR-002: both terms are required. A budget share alone bounds nothing when the caller passes
        // a huge maxResponseSize; an absolute cap alone can still overrun a caller who passed a
        // small one.
        assertThat(EnvelopeEchoBounds.effectiveBudget(10_000_000, 33_000))
                .as("huge cap: the absolute budget binds")
                .isEqualTo(EnvelopeEchoBounds.ECHO_BUDGET);
        assertThat(EnvelopeEchoBounds.effectiveBudget(33_500, 33_000))
                .as("tight cap: the remaining term binds")
                .isEqualTo(500);
    }

    @Test
    void aPageAlreadyOverItsBudgetGetsZeroRatherThanANegativeAllowance() {
        assertThat(EnvelopeEchoBounds.effectiveBudget(33_000, 40_000)).isZero();
    }

    // ---------------------------------------------------------------- the split

    @Test
    void nothingIsClippedWhenTheAggregateAlreadyFits() {
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 0, 600, 21, 0, 0, 300);
        assertThat(allowance.clipped()).isFalse();
        assertThat(allowance.followupEchoFits()).isTrue();
        assertThat(allowance.expansionEntryBytes()).isEqualTo(300);
    }

    @Test
    void anAbsentCarrierIsNotChargedForBytesItWillNeverSpend() {
        // The defect the final review found, twice over. Both carriers are conditional -- the
        // follow-up on hasMore, the expansion hint on the tokens differing from the whitespace split
        // -- and charging one that is not emitted clipped responses whose real echo fit the budget.
        // Here the follow-up is absent: 900 bytes of expansion alone must pass through untouched,
        // even though 900 + a hypothetical 600-byte echo would not have.
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 0, 0, 21, 21, 0, 900);
        assertThat(allowance.clipped()).isFalse();
        assertThat(allowance.expansionEntryBytes()).isEqualTo(900);
    }

    @Test
    void theFollowupEchoIsAllOrNothingAndNeverATruncatedQuery() {
        // A truncated query inside "search '<query>' --cursor <pageInfo.cursor>" is not a shorter
        // command, it is a WRONG one: the query is folded into the cursor fingerprint, so re-issuing
        // it resets paging to the first page. The allowance therefore reports a BOOLEAN -- carry the
        // whole query or fall back to a placeholder -- and never a byte count to truncate to.
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 55, 4_000, 21, 245, 0, 4_000);
        assertThat(allowance.clipped()).isTrue();
        assertThat(allowance.followupEchoFits()).isFalse();
    }

    @Test
    void everythingLeftOverAfterThePlaceholderGoesToTheTokenList() {
        // The token list is the carrier that IS safe to shorten -- entry by entry, never inside an
        // entry -- so it absorbs the remainder.
        //
        // This also pins the omission reserve: omittedCount lives INSIDE the entry the budget is
        // measured over, so its bytes come off the top BEFORE entries are filled. Fill first and add
        // the key after, and the entry overshoots while the token arithmetic still reconciles
        // perfectly -- a green assertion over a broken bound. (A separate test asserted exactly this
        // equation on exactly these inputs; TQ-001 forbids the duplicate, so it lives here.)
        int followupOverhead = 55;
        int placeholder = 21;
        int expansionOverhead = 245;
        EnvelopeEchoBounds.EchoAllowance allowance = EnvelopeEchoBounds.allowance(10_000_000, 0, followupOverhead, 4_000, placeholder, expansionOverhead, 0, 4_000);
        assertThat(allowance.expansionEntryBytes()).isEqualTo(EnvelopeEchoBounds.ECHO_BUDGET
                - followupOverhead - placeholder - expansionOverhead
                - EnvelopeEchoBounds.OMISSION_RESERVE);
    }

    @Test
    void aBudgetConsumedEntirelyByOverheadLeavesZeroRatherThanANegativeAllowance() {
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 900, 4_000, 21, 900, 0, 4_000);
        assertThat(allowance.expansionEntryBytes()).isZero();
        assertThat(allowance.clipped()).isTrue();
    }

    // ---------------------------------------------------------------- entry fitting

    @Test
    void entriesAreDroppedWholeFromTheTailAndNeverTrimmedInside() {
        // FR-005b. A silently shortened identifier is a WRONG identifier, not a bounded one -- the
        // hint exists so an agent can re-issue one of these terms.
        List<String> fitted = EnvelopeEchoBounds.fitEntries(
                List.of("alpha", "bravo", "charlie"), EnvelopeEchoBounds::wireBytes, 10);
        assertThat(fitted).containsExactly("alpha", "bravo");
    }

    @Test
    void aSingleOversizedEntryYieldsAnEmptyListRatherThanATrimmedToken() {
        List<String> fitted = EnvelopeEchoBounds.fitEntries(
                List.of("anExtremelyLongIdentifierName"), EnvelopeEchoBounds::wireBytes, 5);
        assertThat(fitted).isEmpty();
    }

    // ---------------------------------------------------------------- the seam

    @Test
    void disablingRemainingClampLeavesOnlyTheAbsoluteCap() {
        assertThat(EnvelopeEchoBounds.disableForTest(EnvelopeEchoBounds.REMAINING_CLAMP)).isTrue();
        assertThat(EnvelopeEchoBounds.effectiveBudget(33_500, 33_000))
                .as("with the clamp off the remaining term must stop binding")
                .isEqualTo(EnvelopeEchoBounds.ECHO_BUDGET);
    }

    @Test
    void disablingACarrierLeavesThatCarrierUnbounded() {
        assertThat(EnvelopeEchoBounds.disableForTest(EnvelopeEchoBounds.FOLLOWUP_ECHO)).isTrue();
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 55, 4_000, 21, 245, 0, 4_000);
        assertThat(allowance.followupEchoFits())
                .as("with the bound off the whole query is echoed however long it is")
                .isTrue();
    }

    @Test
    void theDisabledSetAccumulatesRatherThanReplaces() {
        // Feature 385's lesson, and it cost a real defect there: a REPLACING set means a loop that
        // disables every bound in turn leaves exactly one off, and an anti-vacuity control built on
        // it silently asserts the wrong thing.
        EnvelopeEchoBounds.disableForTest(EnvelopeEchoBounds.FOLLOWUP_ECHO);
        EnvelopeEchoBounds.disableForTest(EnvelopeEchoBounds.EXPANSION_ENTRIES);
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 55, 4_000, 21, 245, 0, 4_000);
        assertThat(allowance.followupEchoFits()).isTrue();
        assertThat(allowance.expansionEntryBytes()).isEqualTo(4_000);
    }

    @Test
    void anUnknownSeamIdIsRefusedSoATypoCannotSilentlyDisableNothing() {
        // Without this, disableForTest("folowup_echo") would return quietly and the negative control
        // built on it would assert that a bound which was never switched off still bounds. That is
        // the exact shape of a guard that cannot fail.
        assertThat(EnvelopeEchoBounds.disableForTest("no-such-bound")).isFalse();
    }

    @Test
    void enableAllRestoresEveryBound() {
        EnvelopeEchoBounds.disableForTest(EnvelopeEchoBounds.FOLLOWUP_ECHO);
        EnvelopeEchoBounds.enableAllForTest();
        EnvelopeEchoBounds.EchoAllowance allowance =
                EnvelopeEchoBounds.allowance(10_000_000, 0, 55, 4_000, 21, 245, 0, 4_000);
        assertThat(allowance.followupEchoFits()).isFalse();
    }
}
