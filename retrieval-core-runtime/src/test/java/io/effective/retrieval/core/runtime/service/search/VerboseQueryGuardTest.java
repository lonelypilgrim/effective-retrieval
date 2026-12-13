package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.QueryReduction;
import org.junit.jupiter.api.Test;

/**
 * Feature 384 (T011/T013/T014/T015, FR-001..FR-008): the guard's predicate order, bounds, assembly
 * and fallback.
 *
 * <p><strong>What these tests do and do not establish, established by running the sabotages rather
 * than by reasoning about them.</strong> Each predicate's PRESENCE is asserted and each sabotage
 * turns something red: dropping the fast-path exemption, making {@code verbatim} reduce anyway,
 * making the threshold inclusive, dropping {@code TITLE_BUDGET}, removing the output cap,
 * cross-de-duplicating the title, and counting UTF-16 units instead of code points — seven for
 * seven.
 *
 * <p>The one claim that did NOT survive its sabotage is the predicate ORDER. Deleting the blank
 * early-out turns nothing red, because step 5's blank-assembly guard catches the same case: a
 * whitespace-only query assembles to nothing and is passed through either way. So
 * {@link #aFourThousandSpaceQueryReachesTheEmptyQueryPathRatherThanExtraction()} asserts the
 * OUTCOME — a blank query is never reduced, at any length — and not the ordering, which is a
 * clarity decision rather than an observable contract. Saying so is better than leaving an
 * assertion that reads as proof of something it never tested.
 *
 * <p>{@link #anOverThresholdArtifactIdTokenIsExemptRatherThanMerelyTooShort()} is the one input
 * that separates "exempt" from "too short to guard": a short {@code kind:id} is spared by the
 * length check alone, so only an over-threshold one exercises the exemption.
 */
class VerboseQueryGuardTest {

    /** Feature 480 (FR-003): the title-to-terms separator is a blank line iff lead weighting ships. */
    private static final String SEP = io.effective.retrieval.core.api.model.QueryLiterals.LEAD_BOOST != 1.0 ? "\n\n" : " ";

    private static String overThreshold(String seed) {
        StringBuilder b = new StringBuilder(seed);
        while (b.codePointCount(0, b.length()) <= QueryGuardBounds.THRESHOLD) {
            b.append(" and then OrderService placeOrder failed again");
        }
        return b.toString();
    }

    // ---------------------------------------------------------------- predicate order

    @Test
    void aFourThousandSpaceQueryReachesTheEmptyQueryPathRatherThanExtraction() {
        // FR-006a's OUTCOME: a whitespace-only query is never reduced, whatever its length, so the
        // existing empty-query enumeration behaviour is unchanged. Two independent mechanisms enforce
        // it (the early-out and the blank-assembly guard), which is why deleting either alone leaves
        // this green — see the class javadoc.
        String blank = " ".repeat(4000);
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(blank, null);
        assertThat(outcome.executedQuery()).isEqualTo(blank);
        assertThat(outcome.reduction()).isNull();
    }


    @Test
    void everyRealArtifactIdLookupIsUntouchedByTheLengthCheckAlone() {
        // There is no artifact-id EXEMPTION any more — see the guard's step 2. These are all far
        // below the threshold, so the length check spares them, and that is the whole protection a
        // fast-path lookup ever needed. The assertion is the same; what changed is that it no longer
        // depends on a special case that reached past real lookups into pastes that then failed.
        for (String id : new String[]{"java.class:com.example.Foo", "java.method:com.example.Foo.bar",
                "db.table:ORDERS", "config.property:orders.batch.size", "http.endpoint:/orders/{id}",
                "spring.bean:orderService", "mybatis.statement:OrderMapper.selectOrder"}) {
            assertThat(VerboseQueryGuard.apply(id, null).reduction())
                    .as("%s is a fast-path lookup and must not be rewritten", id)
                    .isNull();
        }
    }

    @Test
    void aColonBearingTokenOVERTheThresholdIsGuardedWhateverItLooksLike() {
        // Every shape the retired exemption let through, plus the one it was written for. All are
        // over the threshold, none is a real lookup, and all must be reduced rather than handed
        // verbatim to an index that answers a 1,220-code-point URL with TooComplexToDeterminize.
        for (String q : new String[]{
                "https://example.com/" + "a".repeat(1200),
                "C:\\Users\\x\\" + "b".repeat(1200),
                "www.example.com:8080/" + "abcXYZ/".repeat(200),
                "my.internal.host:9200/_search?q=" + "abcXYZ/".repeat(200),
                "java.class:com.example." + "Deep.".repeat(300) + "Foo"}) {
            assertThat(q.codePointCount(0, q.length())).isGreaterThan(QueryGuardBounds.THRESHOLD);
            assertThat(VerboseQueryGuard.apply(q, null).reduction())
                    .as("%s… must be guarded", q.substring(0, 24)).isNotNull();
        }
        assertThat(VerboseQueryGuard.apply("12:30", null).reduction())
                .as("and a short one is spared by length, as it always was").isNull();
    }



    @Test
    void anOverThresholdQueryContainingAColonButAlsoWhitespaceIsStillGuarded() {
        // A bug report always contains whitespace, so the exemption predicate cannot swallow one —
        // even when the report quotes an artifact id.
        String report = overThreshold("NPE at java.class:com.example.orders.OrderService");
        assertThat(VerboseQueryGuard.apply(report, null).reduction()).isNotNull();
    }

    @Test
    void verbatimIsANoOpEvenAboveTheThreshold() {
        String report = overThreshold("Order fails");
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(report, "verbatim");
        assertThat(outcome.executedQuery()).isEqualTo(report);
        assertThat(outcome.reduction()).isNull();
    }

    @Test
    void anUnrecognisedModeResolvesToAutoRatherThanFailing() {
        String report = overThreshold("Order fails");
        assertThat(VerboseQueryGuard.apply(report, "nonsense").reduction()).isNotNull();
        assertThat(VerboseQueryGuard.apply(report, "nonsense").reduction().mode()).isEqualTo("auto");
    }

    // ---------------------------------------------------------------- the threshold boundary

    @Test
    void aQueryOfExactlyThresholdCodePointsIsUntouched() {
        String exact = "OrderService placeOrder ".repeat(200)
                .substring(0, QueryGuardBounds.THRESHOLD);
        assertThat(exact.codePointCount(0, exact.length())).isEqualTo(QueryGuardBounds.THRESHOLD);
        assertThat(VerboseQueryGuard.apply(exact, null).reduction()).isNull();
    }

    @Test
    void aQueryOfThresholdPlusOneCodePointsIsGuarded() {
        String justOver = ("OrderService placeOrder ".repeat(200))
                .substring(0, QueryGuardBounds.THRESHOLD + 1);
        assertThat(VerboseQueryGuard.apply(justOver, null).reduction()).isNotNull();
    }

    @Test
    void lengthIsCountedInCodePointsNotUtf16Units() {
        // 900 supplementary-plane code points = 1,800 UTF-16 units. A String.length() implementation
        // guards this; the contract does not. Without this fixture every other length assertion here
        // passes under the wrong unit.
        StringBuilder b = new StringBuilder("OrderService ");
        while (b.codePointCount(0, b.length()) < QueryGuardBounds.THRESHOLD - 100) {
            b.appendCodePoint(0x1D400);
        }
        String astral = b.toString();
        assertThat(astral.length()).isGreaterThan(QueryGuardBounds.THRESHOLD);
        assertThat(astral.codePointCount(0, astral.length())).isLessThan(QueryGuardBounds.THRESHOLD);

        assertThat(VerboseQueryGuard.apply(astral, null).reduction()).isNull();
    }

    @Test
    void theReportedOriginalLengthIsTheCodePointCount() {
        String report = overThreshold("Order fails");
        QueryReduction r = VerboseQueryGuard.apply(report, null).reduction();
        assertThat(r.originalLength()).isEqualTo(report.codePointCount(0, report.length()));
        // The `isLessThan(report.length() + 1)` that used to sit here was a tautology on an ASCII
        // fixture (code points == chars). The code-point-vs-UTF-16 distinction is carried by
        // lengthIsCountedInCodePointsNotUtf16Units, which uses astral input, and nowhere else.
    }

    // ---------------------------------------------------------------- assembly and bounds

    @Test
    void assemblesTheFirstLineABlankLineThenTermsInExtractionOrderSeparatedBySingleSpaces() {
        String query = "OrderService fails on retry\n"
                + "Stack: at com.example.orders.OrderDao.findByCustomerId, see Invoice.java, "
                + "call .renderTotals( repeatedly. " + "filler text ".repeat(120);
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        // `OrderService` appears twice on purpose: once as the title, once as an extracted term.
        // FR-004a forbids cross-de-duplicating the title against the terms, because the measured arm
        // did not, and changing it would change the arm the gate is read against.
        // Feature 391 moved TYPE_NAME last, so the two TYPE_NAME hits -- `OrderService` (again, as
        // a term) and `Stack` -- now trail the call receiver and the lower-camel identifier. Before
        // 391 this read "... OrderDao Invoice OrderService Stack renderTotals findByCustomerId".
        // Feature 480 (FR-003): a surviving title is followed by a BLANK line, so the reduced query keeps
        // the title-over-body shape the BM25 phase weights; terms stay in extraction order, single
        // spaces, with NO cross-de-duplication of the title against the terms.
        assertThat(r.executedQuery()).isEqualTo(
                "OrderService fails on retry" + SEP + "OrderDao Invoice renderTotals findByCustomerId OrderService Stack");
        assertThat(r.reason()).isEqualTo("extracted");
        assertThat(r.extractedTermCount()).isEqualTo(6);
    }

    @Test
    void doesNotEmitALeadingSpaceWhenTheFirstLineIsEmpty() {
        String query = "\nOrderService and BillingRunner broke. " + "filler text ".repeat(120);
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r.executedQuery()).doesNotStartWith(" ");
        assertThat(r.executedQuery()).isEqualTo("OrderService BillingRunner");
    }

    @Test
    void doesNotCrossDeduplicateTheTitleAgainstTheTerms() {
        // The measured arm did not, and changing it would change the arm the gate is read against.
        String query = "OrderService is broken\n" + "OrderService again. " + "filler text ".repeat(120);
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r.executedQuery()).isEqualTo("OrderService is broken" + SEP + "OrderService");
    }

    @Test
    void anEnormousFirstLineIsBoundedByTheTitleBudgetNotJustByTheOutputCap() {
        // Renamed and re-pointed: as "neverExceedsTheOutputCap..." this could not fail, because
        // TITLE_BUDGET already bounds this fixture to ~545 code points and OUTPUT_CAP never runs.
        // The cap itself is covered by countsTermsThatOutputCapTruncationRemoved..., which reaches
        // it. What THIS fixture can actually prove is the title budget.
        String hugeFirstLine = "OrderService ".repeat(400);
        String query = hugeFirstLine + "\nBillingRunner InvoiceRenderer";
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        String executed = r.executedQuery();
        // The title contribution is the leading run before the first EXTRACTED term. Terms follow
        // the title, so `indexOf("BillingRunner")` is not the title's end — "OrderService" is
        // extracted too and sits between them. Measure the title itself.
        String titlePart = executed.substring(0, executed.indexOf(" OrderService"));
        assertThat(titlePart.codePointCount(0, titlePart.length()))
                .as("the title is clipped to TITLE_BUDGET, well under OUTPUT_CAP")
                .isLessThanOrEqualTo(QueryGuardBounds.TITLE_BUDGET);
        assertThat(executed)
                .as("and the identifiers the budget exists to protect all survive")
                .contains("BillingRunner", "InvoiceRenderer");
        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void keepsHalfTheExecutedQueryForIdentifiersWhenTheFirstLineIsLong() {
        // TITLE_BUDGET exists so a pathological first line cannot push out every identifier — the
        // higher-value half, and the only half that clears the gate alone.
        String hugeFirstLine = "words ".repeat(400);
        String query = hugeFirstLine + "\nBillingRunner InvoiceRenderer OrderService";
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r.executedQuery()).contains("BillingRunner", "InvoiceRenderer", "OrderService");
        String title = r.executedQuery().substring(0, r.executedQuery().indexOf("BillingRunner"));
        assertThat(title.codePointCount(0, title.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.TITLE_BUDGET + 1);
    }

    @Test
    void neverExceedsTheOutputCapForASingleUnbrokenTokenLongerThanTheCap() {
        String monster = "A" + "b".repeat(3999);
        QueryReduction r = VerboseQueryGuard.apply(monster, null).reduction();
        String executed = r.executedQuery();
        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void countsTermsThatOutputCapTruncationRemovedFromTheExecutedString() {
        // FR-008a: the count is what extraction produced, and the executed text is reported beside
        // it, so a caller can see the discrepancy instead of it being hidden in a recomputed number.
        StringBuilder b = new StringBuilder("Failure report\n");
        for (int i = 0; i < QueryGuardBounds.MAX_TERMS; i++) {
            // Zero-padded: see everySegmentIsAWholeToken -- an unpadded suffix makes one term a
            // proper prefix of another and the whole-token assertion stops discriminating.
            b.append("VeryLongDistinctTypeNameNumber").append(String.format("%02d", i)).append(' ');
        }
        QueryReduction r = VerboseQueryGuard.apply(b.toString(), null).reduction();
        assertThat(r.extractedTermCount()).isEqualTo(QueryGuardBounds.MAX_TERMS);
        String executed = r.executedQuery();
        // Feature 391: OUTPUT_CAP is a ceiling, not an exact landing point, because the cut now
        // moves back to the last token boundary. The clipping is still proved by length -- the
        // assembly is far longer than the cap -- and additionally by the tail being a COMPLETE
        // term, which is the property 391 added and which an exact-1000 assertion cannot express.
        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP)
                .isGreaterThan(QueryGuardBounds.OUTPUT_CAP - 40);
        assertThat(executed).doesNotEndWith("VeryLongDistinctTypeName");
        java.util.Set<String> vocabulary =
                paddedTermVocabulary("VeryLongDistinctTypeNameNumber", QueryGuardBounds.MAX_TERMS);
        vocabulary.add("Failure");
        vocabulary.add("report");
        everySegmentIsAWholeToken(executed, vocabulary);
        // NOT asserted by absence of term 39: "Failure" (from the title) is itself the first
        // TYPE_NAME term, so term 39 is pushed past MAX_TERMS and would be missing anyway.
    }

    @Test
    void doesNotSplitASurrogatePairWhenTruncating() {
        // The cut must land INSIDE a pair, or this asserts nothing. Two earlier fixtures failed that
        // way: the first never truncated at all, and the second truncated at an even char offset,
        // which is a pair boundary — both stayed green when offsetByCodePoints was swapped for a
        // plain substring.
        //
        // One leading ASCII character makes every subsequent pair start at an ODD char index, so a
        // char-based cut at TITLE_BUDGET (500, even) lands between the halves of the 250th pair and
        // leaves an orphaned high surrogate. A code-point-based cut cannot.
        String title = "A" + "\uD835\uDC00".repeat(QueryGuardBounds.THRESHOLD + 200);
        String query = title + "\nBillingRunner";
        assertThat(title.codePointCount(0, title.length()))
                .as("the title must exceed TITLE_BUDGET or the cut never happens")
                .isGreaterThan(QueryGuardBounds.TITLE_BUDGET);
        assertThat(query.codePointCount(0, query.length()))
                .as("and the query must exceed THRESHOLD or the guard never runs")
                .isGreaterThan(QueryGuardBounds.THRESHOLD);

        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r).isNotNull();
        String executed = r.executedQuery();

        assertThat(executed.length())
                .as("truncation really happened")
                .isLessThan(title.length());
        for (int i = 0; i < executed.length(); i++) {
            char c = executed.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assertThat(i + 1)
                        .as("orphaned HIGH surrogate at index %d — the cut split a pair", i)
                        .isLessThan(executed.length());
                assertThat(Character.isLowSurrogate(executed.charAt(i + 1)))
                        .as("high surrogate at %d is not followed by its low half", i).isTrue();
                i++;   // step OVER the low half; re-inspecting it reports every valid pair as an orphan
            } else {
                assertThat(Character.isLowSurrogate(c))
                        .as("orphaned LOW surrogate at index %d", i).isFalse();
            }
        }
    }

    // ---------------------------------------------------------------- the blank fallback

    @Test
    void usesTheBlankFallbackOnlyWhenTheFirstLineIsEmptyAndExtractionFoundNothing() {
        String query = "\n" + "the order does not appear after checkout and nothing is logged ".repeat(30);
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r.reason()).isEqualTo("blank_fallback");
        assertThat(r.extractedTermCount()).isZero();
        assertThat(r.executedQuery().codePointCount(0, r.executedQuery().length()))
                .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
    }

    @Test
    void doesNotUseTheBlankFallbackForATitledProseOnlyReport() {
        // THE NEGATIVE HALF, and the reason QueryReduction's invariant is one-way: a titled report
        // with no identifiers reduces to its first line with reason `extracted` and zero terms.
        String query = "the invoice total is wrong\n"
                + "the order does not appear after checkout and nothing is logged ".repeat(30);
        QueryReduction r = VerboseQueryGuard.apply(query, null).reduction();
        assertThat(r.reason()).isEqualTo("extracted");
        assertThat(r.extractedTermCount()).isZero();
        assertThat(r.executedQuery()).isEqualTo("the invoice total is wrong");
    }

    @Test
    void anInvisibleFirstLineDoesNotProduceAOneCharacterExecutedQuery() {
        // A guaranteed blank-out that String.isBlank() cannot see: Character.isWhitespace('\u00A0')
        // is FALSE, so an NBSP first line is neither blank nor strippable and the guard published a
        // ONE-code-point executed query as the query that ran. NBSP and U+200B are precisely what a
        // Jira, Confluence or browser copy-paste carries — the stated source of these queries.
        String prose = "the quick brown fox jumps over lazy dog ".repeat(40);
        for (String invisible : new String[]{"\u00A0", "\u200B", "\uFEFF", "\u2007", "\u202F",
                "\u00AD"}) {
            QueryReduction r = VerboseQueryGuard.apply(invisible + "\n" + prose, null).reduction();
            assertThat(r).isNotNull();
            assertThat(r.reason())
                    .as("U+%04X must route to the blank fallback", invisible.codePointAt(0))
                    .isEqualTo("blank_fallback");
            // Feature 391: the bound is now a CEILING here rather than an exact length, because
            // the cut lands on a token boundary and so is usually a few code points short of it.
            // The property this test defends is unchanged and is what the name says -- the executed
            // query must not collapse to one character -- so it is asserted as a range with a floor
            // far above 1. Pinning the exact 500 would re-pin the code-point cut this feature
            // removed, which is fixing the instrument to match the old code.
            assertThat(r.executedQuery().codePointCount(0, r.executedQuery().length()))
                    .as("U+%04X must not yield a one-character query", invisible.codePointAt(0))
                    .isBetween(QueryGuardBounds.BLANK_FALLBACK - 40, QueryGuardBounds.BLANK_FALLBACK);
        }
    }

    @Test
    void aHangulFillerFirstLineIsTREATEDASCONTENTAndThatIsRecordedNotHidden() {
        // U+3164 is invisible but Unicode calls it a LETTER, so hasSearchableContent admits it and
        // this case is NOT fixed. Asserted so the limit is a recorded fact rather than a gap someone
        // rediscovers: excluding it would mean a hand-kept exception list, which is the thing that
        // predicate exists to avoid.
        String prose = "the quick brown fox jumps over lazy dog ".repeat(40);
        QueryReduction r = VerboseQueryGuard.apply("\u3164\n" + prose, null).reduction();
        assertThat(r.reason()).isEqualTo("extracted");
        assertThat(r.executedQuery()).isEqualTo("\u3164");
    }


    @Test
    void everyUnicodeLineTerminatorEndsTheTitle() {
        for (String nl : new String[]{"\n", "\r", "\u000B", "\u000C", "\u0085", "\u2028",
                "\u2029"}) {
            String q = "TitleLine" + nl + "BodyRunner ".repeat(200);
            QueryReduction r = VerboseQueryGuard.apply(q, null).reduction();
            assertThat(r.executedQuery())
                    .as("U+%04X must end the title", nl.codePointAt(0))
                    .startsWith("TitleLine" + SEP);
        }
    }

    @Test
    void neverEmitsABlankExecutedQuery() {
        for (String q : new String[]{
                "\n" + "the and for with this that ".repeat(200),
                "\n\n\n" + "a b c ".repeat(400),
                "   \n   " + "of to in on ".repeat(300),
                "\u00A0\n" + "the and for with ".repeat(200),
                "\u200B\u00A0\uFEFF\n" + "of to in on ".repeat(300)}) {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(q, null);
            assertThat(outcome.executedQuery()).isNotBlank();
        }
    }

    @Test
    void isIdempotentBecauseItsOutputCannotExceedItsOwnThreshold() {
        String report = overThreshold("Order fails on OrderService");
        String once = VerboseQueryGuard.apply(report, null).executedQuery();
        assertThat(VerboseQueryGuard.apply(once, null).reduction())
                .as("the reduced query is at or below THRESHOLD, so re-applying does nothing")
                .isNull();
    }

    // ---------------------------------------------------------------- feature 391 / ROADMAP #286

    /**
     * Every whitespace- or NBSP-delimited segment of {@code text} must be a member of
     * {@code vocabulary} — EXACT membership in a closed set, never a regex.
     *
     * <p><strong>The first version of this helper took a regex and was vacuous.</strong> It matched
     * segments against shapes like {@code Token\d+}, and {@code Token6} is both a match for that
     * shape AND a proper prefix of {@code Token63} — so a code-point cut landing inside a token's
     * digits produced a fragment the assertion happily accepted. Two of the three tests using it
     * stayed GREEN under the sabotage that reverts {@code cap()} to code-point truncation, which is
     * the definition of a guard that cannot fail. Closed-set membership has no such hole: a proper
     * prefix of a member is not itself a member, unless the fixture is built with one token a
     * prefix of another, which is why the vocabularies below are chosen so none is.
     */
    private static void everySegmentIsAWholeToken(String text, java.util.Set<String> vocabulary) {
        String[] segments = text.split("[\\s\\u00A0]+");
        for (int i = 0; i < segments.length; i++) {
            if (!segments[i].isEmpty()) {
                assertThat(segments[i])
                        .as("segment %d of %d in the executed query", i + 1, segments.length)
                        .isIn(vocabulary);
            }
        }
    }

    /** Terms whose zero-padded suffixes mean no member is a proper prefix of another. */
    private static java.util.Set<String> paddedTermVocabulary(String stem, int count) {
        java.util.Set<String> v = new java.util.HashSet<>();
        for (int i = 0; i < count; i++) {
            v.add(stem + String.format("%02d", i));
        }
        return v;
    }

    @Test
    void outputCapCutsAtATokenBoundaryWhenTheWindowHasOne() {
        // SC-003. The assembly must genuinely exceed OUTPUT_CAP or this proves nothing: the obvious
        // "many terms" input stops at ~289 code points, because MAX_TERMS = 40 binds long before
        // the 1,000-code-point cap does. A long title plus forty long terms is what reaches it.
        // Suffixes are zero-padded so that no term is a proper prefix of another: with plain
        // integers, a cut inside "…Number12" yields "…Number1", which a prefix-accepting assertion
        // would wave through.
        StringBuilder terms = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            terms.append("VeryLongDistinctTypeNameNumber").append(String.format("%02d", i)).append(' ');
        }
        String query = "A".repeat(40) + " " + terms + "\n" + terms;

        String executed = VerboseQueryGuard.apply(query, "auto").executedQuery();

        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
        java.util.Set<String> vocabulary = paddedTermVocabulary("VeryLongDistinctTypeNameNumber", 60);
        vocabulary.add("A".repeat(40));
        everySegmentIsAWholeToken(executed, vocabulary);
    }

    @Test
    void titleBudgetCutsAtATokenBoundaryAcrossANonBreakingSpace() {
        // Two things at once, and both are load-bearing.
        //
        // TITLE_BUDGET is the second of the three cap() call sites, and research D3 applies one
        // truncation rule to all of them rather than leaving two semantics in one method. The title
        // is the only site whose text is prose, so it is also the only place the delimiter CHOICE
        // is observable.
        //
        // The separator here is U+00A0, which is the single reason D4 recognises NBSP as well as
        // whitespace: Character.isWhitespace('\u00A0') is FALSE, so an isWhitespace-only
        // implementation finds no boundary in the window and falls back to a mid-token code-point
        // cut. That is the saboteur this test exists to kill.
        // The token length is chosen so the TITLE_BUDGET cut lands INSIDE a token body rather than
        // on a separator: each unit is 15 code points ("Alphabetatoken" + U+00A0), and
        // 500 = 33 * 15 + 5, so a code-point cut leaves the fragment "Alpha". The first draft of
        // this test used "Token" + an integer and was VACUOUS twice over -- the cut landed in the
        // digits and the assertion accepted prefixes.
        StringBuilder title = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            title.append("Alphabetatoken").append('\u00A0');
        }
        String query = title + "\nbody text";

        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
        String executed = outcome.executedQuery();

        // REACHABILITY FIRST, and it is not ceremony: an earlier draft of this fixture was 900 code
        // points, so the guard never fired, the executed query was the input verbatim, and every
        // assertion below passed trivially. The sabotage that removes the NBSP clause turned
        // NOTHING red, which is how it was caught. Assert the guard ran before asserting what it
        // produced.
        assertThat(outcome.reduction()).as("the guard must actually fire").isNotNull();
        assertThat(query.codePointCount(0, query.length())).isGreaterThan(QueryGuardBounds.THRESHOLD);

        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
        everySegmentIsAWholeToken(executed, java.util.Set.of("Alphabetatoken", "body", "text"));
    }

    @Test
    void blankFallbackReachesTheBranchAndCutsAtATokenBoundary() {
        // BLANK_FALLBACK is the third cap() call site. Reaching it is half the test: it fires only
        // when the first line is empty AND extraction yields nothing, so the fixture is a leading
        // newline followed by all-lowercase words with no dot, no underscore and no capital.
        //
        // The pre-impl gate read `cap(query, BLANK_FALLBACK)` as capping the constant and concluded
        // this branch could never exercise the new cut. It caps the QUERY: the reason below is
        // asserted, not assumed, and the 4,000-code-point input is cut to the 500-code-point bound.
        // Word lengths are chosen so the 500-code-point cut lands INSIDE a word: each unit is 15
        // code points ("abcdefghij klm "), and 500 = 33 * 15 + 5, so a code-point cut leaves
        // "abcde". The first draft repeated "abcdefg hij " (12 code points), where 500 % 12 == 8
        // falls exactly on a separator -- so the OLD cap() already produced a whole token and this
        // test could not fail.
        StringBuilder query = new StringBuilder("\n");
        for (int i = 0; i < 200; i++) {
            query.append("abcdefghij klm ");
        }

        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query.toString(), "auto");
        String executed = outcome.executedQuery();

        assertThat(outcome.reduction()).isNotNull();
        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
        assertThat(executed.codePointCount(0, executed.length()))
                .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
        everySegmentIsAWholeToken(executed, java.util.Set.of("abcdefghij", "klm"));
    }

    @Test
    void theBoundaryCutNeverSwitchesTheGuardOff() {
        // REGRESSION, found by the fresh-Opus final review and reproduced on real classes before
        // being fixed. Feature 391's boundary cut could return a prefix that is non-empty but has
        // no letter or digit in it. At the BLANK_FALLBACK call site that fails hasSearchableContent,
        // and apply() then passes the WHOLE query through: a 1,433-code-point paste reached Lucene
        // completely unreduced, which is the exact outcome feature 384 exists to prevent. On master
        // the same input reduced to 500 code points.
        //
        // The shape is a realistic Jira/Confluence paste, which is the population this guard's own
        // javadoc names as its source: a blank first line, then a BOM and a non-breaking space,
        // then one very long lowercase URL with no other delimiter anywhere.
        StringBuilder query = new StringBuilder("\n\uFEFF\u00A0");
        while (query.codePointCount(0, query.length()) < 1400) {
            query.append("https://example.com/a/very/long/lowercase/path/segment/");
        }

        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query.toString(), "auto");

        assertThat(outcome.reduction())
                .as("an over-threshold query must never pass through unreduced")
                .isNotNull();
        assertThat(outcome.executedQuery().codePointCount(0, outcome.executedQuery().length()))
                .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
        // The conservative fallback is deliberate: when cutting at the boundary would destroy the
        // last searchable character, the code-point cut is used instead. That keeps a fragment,
        // which is the defect this feature removes elsewhere -- a fragment is vastly better than
        // switching the guard off, because the bound is a correctness property and
        // fragment-freedom is a quality one.
        assertThat(outcome.executedQuery()).containsPattern("[\\p{L}\\p{N}]");
    }

    @Test
    void theBoundaryCutDoesNotChangeTheReportedTermCount() {
        // FR-016, inherited from 384: extractedTermCount reports what EXTRACTION produced, even
        // when OUTPUT_CAP clips terms back out of the executed string. Moving the cut earlier must
        // not start counting the surviving terms instead -- that would make the field describe the
        // string rather than the extraction, and an agent reading it would under-count what ran.
        StringBuilder terms = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            terms.append("VeryLongDistinctTypeNameNumber").append(i).append(' ');
        }
        String query = "A".repeat(40) + " " + terms + "\n" + terms;

        QueryReduction reduction = VerboseQueryGuard.apply(query, "auto").reduction();

        assertThat(reduction).isNotNull();
        assertThat(reduction.extractedTermCount())
                .isEqualTo(QueryIdentifierExtractor.extract(query).size());
    }

    @Test
    void everyRecogniserShapeBelowTheThresholdIsPassedThroughByteIdentically() {
        // FR-010 / SC-004, unit half. Length padding alone would not catch a predicate-order
        // regression, because the guard would still be exempting on length. One input per
        // recogniser shape is what makes this the saboteur it is meant to be: move extract() above
        // the length test and every one of these changes.
        for (String query : new String[]{
                "thrown from com.example.orders.OrderService today",
                "see InvoiceRenderer.java line 40",
                "the CachingConnectionFactory misbehaves",
                "it happens in .placeOrder( on retry",
                "findByCustomerId gives nothing",
                "MAX_RETRY_COUNT was exceeded"}) {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            assertThat(outcome.executedQuery()).isEqualTo(query);
            assertThat(outcome.reduction()).isNull();
        }
    }

    @Test
    void verbatimIsByteIdenticalOnInputsThatTheGuardWouldOtherwiseReduce() {
        // FR-009 / SC-005. Over-threshold inputs are the only ones that prove anything here: a
        // short query is spared by the length check whatever verbatim does. This is also the arm
        // the benchmark measures the guard with, so a change here destroys the instrument.
        StringBuilder terms = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            terms.append("VeryLongDistinctTypeNameNumber").append(i).append(' ');
        }
        StringBuilder blank = new StringBuilder("\n");
        for (int i = 0; i < 200; i++) {
            blank.append("abcdefg hij ");
        }
        for (String query : new String[]{terms.toString(), blank.toString(), "T" + "a".repeat(1400)}) {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "verbatim");
            assertThat(outcome.executedQuery()).isEqualTo(query);
            // FR-009 is broader than executed-query identity: verbatim must be a NO-OP, so the
            // envelope must report no reduction at all rather than reporting one that happened to
            // change nothing.
            assertThat(outcome.reduction()).isNull();
        }
    }

    // ---------------------------------------------------------------- feature 480 literals (FR-003)

    @Test
    void literalsRideBetweenTheTitleAndTheTermsDeduplicatedAgainstThem() {
        String got = VerboseQueryGuard.assemble("Remember me fails",
                java.util.List.of("token-validity-seconds", "OrderService"), java.util.List.of("orderservice", "RememberMeParser"));
        assertThat(got).isEqualTo("Remember me fails\n\ntoken-validity-seconds OrderService RememberMeParser");
    }

    @Test
    void eightMaximumLengthLiteralsCannotCrowdOutTheExtractedTerms() {
        java.util.List<String> literals = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            literals.add("k" + i + "-" + "x".repeat(io.effective.retrieval.core.api.model.QueryLiterals.MAX_CODE_POINTS - 3));
        }
        String got = VerboseQueryGuard.assemble("Title " + "t".repeat(QueryGuardBounds.TITLE_BUDGET),
                literals, java.util.List.of("OrderService", "placeOrder"));

        assertThat(got).contains("OrderService").contains("placeOrder");
        assertThat(got.codePointCount(0, got.length())).isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
        assertThat(got).contains(literals.get(0)).doesNotContain(literals.get(1));
    }

    @Test
    void aLiteralThatDoesNotFitIsSkippedWholeAndALaterShortOneStillJoins() {
        String big = "a-" + "b".repeat(VerboseQueryGuard.LITERAL_BUDGET);
        String got = VerboseQueryGuard.assemble("", java.util.List.of(big, "read-only"), java.util.List.of("OrderDao"));
        assertThat(got).isEqualTo("read-only OrderDao");
    }

    @Test
    void theBlankLineShapeShipsOnlyWithLeadWeighting() {
        java.util.List<String> terms = java.util.List.of("OrderDao", "Invoice");
        assertThat(VerboseQueryGuard.assemble("Order fails", java.util.List.of(), terms, true))
                .isEqualTo("Order fails\n\nOrderDao Invoice");
        // Off: exactly 384's single space-joined line.
        assertThat(VerboseQueryGuard.assemble("Order fails", java.util.List.of(), terms, false))
                .isEqualTo("Order fails OrderDao Invoice");
    }

    // ---------------------------------------------------------------- feature 480: the shipped reduction

    @Test
    void aLongIssueReducesToTitleBlankLineLiteralsThenTerms() {
        String report = "Can not parameterize remember me token validity\n\n"
                + "A property expression is not resolved for attribute \"token-validity-seconds\" in "
                + "RememberMeBeanDefinitionParser. Other expressions resolve. " + "filler text ".repeat(120);

        QueryReduction r = VerboseQueryGuard.apply(report, null).reduction();

        assertThat(r).isNotNull();
        String executed = r.executedQuery();
        assertThat(executed).startsWith("Can not parameterize remember me token validity" + SEP);
        assertThat(executed).contains("token-validity-seconds").contains("RememberMeBeanDefinitionParser");
        assertThat(executed.indexOf("token-validity-seconds"))
                .isLessThan(executed.indexOf("RememberMeBeanDefinitionParser"));
        assertThat(executed.codePointCount(0, executed.length())).isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void theExtractedTermCountExcludesTheLiterals() {
        String withLiteral = "Title words here\n\nsee \"token-validity-seconds\" in OrderService. "
                + "filler text ".repeat(120);
        String without = "Title words here\n\nsee the token setting in OrderService. " + "filler text ".repeat(120);

        assertThat(VerboseQueryGuard.apply(withLiteral, null).reduction().extractedTermCount())
                .isEqualTo(VerboseQueryGuard.apply(without, null).reduction().extractedTermCount());
    }

    @Test
    void aPastedStackTraceAddsNoLiteralsToTheReducedQuery() {
        StringBuilder trace = new StringBuilder("Server fails to start\n\njava.lang.IllegalStateException: boom\n");
        for (int i = 0; i < 40; i++) {
            trace.append("\tat org.acme.p").append(i).append(".Foo.bar(Foo.java:").append(i + 10).append(")\n");
        }
        String executed = VerboseQueryGuard.apply(trace.toString(), null).executedQuery();

        assertThat(executed).doesNotContain("Foo.java").doesNotContain("org.acme.p0");
        assertThat(executed).startsWith("Server fails to start" + SEP);
    }

    @Test
    void verbatimModeIgnoresTheLiteralsAndTheLeadShape() {
        String report = "Title\n\n\"token-validity-seconds\" " + "filler text ".repeat(120);
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(report, "verbatim");
        assertThat(outcome.executedQuery()).isEqualTo(report);
        assertThat(outcome.reduction()).isNull();
    }

    @Test
    void aShortQueryIsNeverReshapedEvenWithALiteralAndABlankLine() {
        String shortQuery = "Remember me fails\n\n\"token-validity-seconds\" is ignored";
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(shortQuery, null);
        assertThat(outcome.executedQuery()).isEqualTo(shortQuery);
        assertThat(outcome.reduction()).isNull();
    }

    @Test
    void literalsAreDeduplicatedCaseInsensitivelyAgainstEachOtherAndTheTerms() {
        String got = VerboseQueryGuard.assemble("T", java.util.List.of("Read-Only", "read-only", "a-b"),
                java.util.List.of("A-B", "OrderDao"), true);
        assertThat(got).isEqualTo("T\n\nRead-Only a-b OrderDao");
    }

    @Test
    void theLiteralBudgetCountsCodePointsPlusOneSeparatorEach() {
        int room = VerboseQueryGuard.LITERAL_BUDGET;
        String exact = "a-" + "b".repeat(room - 3);                    // room - 1 code points + 1 separator
        String over = "c-" + "d".repeat(room - 2);                     // room code points + 1 separator
        assertThat(VerboseQueryGuard.assemble("", java.util.List.of(exact), java.util.List.of("X"), true))
                .isEqualTo(exact + " X");
        assertThat(VerboseQueryGuard.assemble("", java.util.List.of(over), java.util.List.of("X"), true))
                .isEqualTo("X");
    }

    @Test
    void anEmptyTitleNeverGetsABlankLineWhateverTheShape() {
        assertThat(VerboseQueryGuard.assemble("", java.util.List.of("a-b"), java.util.List.of("OrderDao"), true))
                .isEqualTo("a-b OrderDao");
    }

    @Test
    void aShortLiteralNeverPullsAnUnsearchablePasteOffThe393Window() {
        // Diff gate r1: literals joined the assembly BEFORE the 393 test, so a rule-line paste over prose whose
        // only joiner token is `read-only` executed `-----...\n\nread-only` instead of the re-anchored window.
        String rule = "-".repeat(600);
        String prose = "the export button stays read-only after the save completes ".repeat(30);
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(rule + "\n" + prose, null);

        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
        assertThat(outcome.executedQuery()).startsWith("the export button stays read-only");
        assertThat(outcome.executedQuery().codePointCount(0, outcome.executedQuery().length()))
                .isGreaterThan(QueryGuardBounds.BLANK_FALLBACK - 40);
    }

    @Test
    void aLiteralStillRidesWhenTheAssemblyWasSearchableWithoutIt() {
        String report = "Remember me fails\n\nCan not parameterize \"token-validity-seconds\" in RememberMeParser "
                + "filler text ".repeat(120);
        VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(report, null);

        assertThat(outcome.reduction().reason()).isEqualTo(QueryGuardBounds.REASON_EXTRACTED);
        assertThat(outcome.executedQuery()).contains("token-validity-seconds");
    }
}
