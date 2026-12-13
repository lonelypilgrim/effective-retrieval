package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 384 (T009, FR-004/FR-005): one test per recogniser, per policy, and per degenerate case. */
class QueryIdentifierExtractorTest {

    @Test
    void recognisesAnFqnByItsTypeTail() {
        assertThat(QueryIdentifierExtractor.extract("thrown from com.example.orders.OrderService today"))
                .containsExactly("OrderService");
    }

    @Test
    void recognisesAJavaFileNameByItsStem() {
        assertThat(QueryIdentifierExtractor.extract("see InvoiceRenderer.java line 40"))
                .containsExactly("InvoiceRenderer");
    }

    @Test
    void recognisesACapitalisedMultiHumpTypeName() {
        assertThat(QueryIdentifierExtractor.extract("the CachingConnectionFactory misbehaves"))
                .containsExactly("CachingConnectionFactory");
    }

    @Test
    void recognisesACallReceiver() {
        assertThat(QueryIdentifierExtractor.extract("it happens in .placeOrder( on retry"))
                .containsExactly("placeOrder");
    }

    @Test
    void recognisesALowerCamelIdentifier() {
        assertThat(QueryIdentifierExtractor.extract("findByCustomerId gives nothing"))
                .containsExactly("findByCustomerId");
    }

    @Test
    void emitsTermsInRecogniserOrderThenFirstAppearance() {
        // RECOGNISER ORDER IS THE CONTRACT, and feature 391 renegotiated it deliberately. Both the
        // expectation below and this rationale changed together; updating the list alone would have
        // left a comment asserting a rule the code no longer follows.
        //
        // 384's rationale was "OUTPUT_CAP truncation drops from the tail", so it ran the noisy
        // TYPE_NAME third to protect its hits. That is true of the assembled STRING and wrong for
        // the TERM cap, whose tail is the last RECOGNISERS TO RUN: addAll stops when MAX_TERMS is
        // full, so whoever runs last is who the cap silences. On a report whose paragraphs begin
        // "Yesterday", "Today", "However", TYPE_NAME filled all 40 slots and CALL_RECEIVER and
        // CAMEL_CASE were never reached. TYPE_NAME therefore runs LAST now, and BillingRunner moves
        // from third to sixth here — that relocation IS the contract change.
        //
        // MAX_RETRY_COUNT is in this fixture on purpose. Without an underscore surface the golden
        // stays green with UNDERSCORE deleted or run last, which would make it a snapshot rather
        // than a contract. See contracts/recogniser-order.md for the three saboteurs it kills.
        List<String> terms = QueryIdentifierExtractor.extract(
                "placeOrderNow broke after com.example.orders.OrderService changed, see Invoice.java, "
                        + "class BillingRunner, call .renderTotals( after MAX_RETRY_COUNT exceeded");
        assertThat(terms).containsExactly(
                "OrderService", "Invoice", "MAX_RETRY_COUNT", "renderTotals", "placeOrderNow",
                "BillingRunner");
    }

    @Test
    void recoversUnderscoreBearingIdentifierSurfaces() {
        // ROADMAP #286 (a): these extracted to NOTHING before feature 391 -- TYPE_NAME and
        // CAMEL_CASE use [\p{L}\p{N}], which excludes '_', so a constant quoted in a bug report
        // was dropped entirely. Exact lists, not isNotEmpty: the surface must be the WHOLE
        // identifier, never a fragment of it.
        assertThat(QueryIdentifierExtractor.extract("MAX_RETRY_COUNT was exceeded"))
                .containsExactly("MAX_RETRY_COUNT");
        assertThat(QueryIdentifierExtractor.extract("ORDER_STATUS was wrong"))
                .containsExactly("ORDER_STATUS");
        assertThat(QueryIdentifierExtractor.extract("OrderService_v2 regressed"))
                .containsExactly("OrderService_v2");
        assertThat(QueryIdentifierExtractor.extract("Foo_MembersInjector is null"))
                .containsExactly("Foo_MembersInjector");
        assertThat(QueryIdentifierExtractor.extract("getFoo_bar returns nothing"))
                .containsExactly("getFoo_bar");
    }

    @Test
    void underscoreCapableRecognisersDoNotRegress() {
        // FR-003: FQN, JAVA_FILE and CALL_RECEIVER already admitted '_' before 391, and each must
        // still do so INDEPENDENTLY.
        //
        // THE OBVIOUS FIXTURES CANNOT TEST THIS, and the first draft of this test used them.
        // `My_Invoice.java` and `.render_totals(` are both claimed by UNDERSCORE, which runs before
        // JAVA_FILE's surface reaches the list and before CALL_RECEIVER runs at all -- so stripping
        // '_' from either of those two classes left the output byte-identical and this test green.
        // The sweep's sabotage (e) strips all three AT ONCE, so FQN's failure carried the red and
        // the other two legs were never exercised. A conjunction is not three tests.
        //
        // Each fixture below is therefore chosen so UNDERSCORE CANNOT claim the token: the pattern
        // requires at least one character after the underscore, so a trailing-underscore surface is
        // reachable only by the class under test.
        assertThat(QueryIdentifierExtractor.extract("in com.example.a.Bee_ now"))
                .as("FQN must keep '_' in its tail class")
                .containsExactly("Bee_");
        assertThat(QueryIdentifierExtractor.extract("see My_.java there"))
                .as("JAVA_FILE must keep '_' in its stem class")
                .containsExactly("My_");
        assertThat(QueryIdentifierExtractor.extract("then .foo_( threw"))
                .as("CALL_RECEIVER must keep '_' in its receiver class")
                .containsExactly("foo_");
    }

    @Test
    void anUnderscorePackageSegmentIsClaimedAfterTheFqnTailNotInsteadOfIt() {
        // A consequence of 391 the ROADMAP row did not predict, recorded as a decision rather than
        // discovered later as a surprise: FQN contributes only the type TAIL, so an
        // underscore-bearing PACKAGE segment is now claimed by UNDERSCORE and enters the query.
        // Accepted -- `my_pkg` is a real identifier the reporter typed, and excluding it would mean
        // teaching UNDERSCORE about dot context for no measured benefit.
        //
        // The ORDER is what this test pins, which is what makes it more than a copy of the
        // regression test above: FQN runs before UNDERSCORE, so the type tail must come first. If
        // UNDERSCORE were ever moved ahead of FQN it would claim `my_pkg` first and the tail second,
        // and that reordering would be invisible to every other assertion in this file.
        assertThat(QueryIdentifierExtractor.extract("in com.example.my_pkg.Order_Service now"))
                .containsExactly("Order_Service", "my_pkg");
    }

    @Test
    void stoplistAndMinTermLengthStillApplyToUnderscoreSurfaces() {
        // FR-002 "subject to the existing filters": recovery must not widen them.
        //
        // MIN_TERM_LENGTH cannot exclude any underscore surface, and saying so is more useful than
        // asserting it: the pattern needs at least one character, an underscore and one more, so
        // its shortest possible match is exactly three code points -- the threshold itself. `a_b`
        // is therefore KEPT, and a test asserting it dropped would be asserting the opposite of the
        // spec, which is what the first draft of this test did.
        assertThat(QueryIdentifierExtractor.extract("a_b failed")).containsExactly("a_b");
        assertThat(QueryIdentifierExtractor.extract("ab failed")).isEmpty();
        // The stoplist is checked on the whole surface, so an underscore term is never silenced by
        // the words inside it -- `the_and` survives although both halves are stoplisted.
        assertThat(QueryIdentifierExtractor.extract("the_and appeared")).containsExactly("the_and");
        assertThat(QueryIdentifierExtractor.extract("Exception was thrown")).isEmpty();
    }

    @Test
    void precisRecognisersSurviveSentenceOpenerFlood() {
        // SC-002 / SC-002a, and the reason feature 391 ships (a) and (b) together.
        //
        // The fixture floods MAX_TERMS with capitalised English sentence-openers. Under HEAD order
        // TYPE_NAME ran third and consumed all 40 slots, so .placeOrder( and findByCustomerId were
        // never reached. It does NOT assert a late TYPE_NAME-only token such as OrderDao: that is
        // unrecoverable under every available mechanism (reordering gives TYPE_NAME FEWER slots),
        // so such an assertion would be either vacuous or unsatisfiable.
        //
        // The underscore surfaces are here for FR-004b. An implementation that recovered them by
        // WIDENING TYPE_NAME's body class -- the change 384 measured -- would make them
        // TYPE_NAME-class and this reorder would then re-drop them under exactly this flood. That
        // saboteur passes recoversUnderscoreBearingIdentifierSurfaces and must fail here.
        List<String> terms = QueryIdentifierExtractor.extract(flood());
        assertThat(terms).hasSize(QueryGuardBounds.MAX_TERMS);
        assertThat(terms).contains("placeOrder", "findByCustomerId", "MAX_RETRY_COUNT", "getFoo_bar");
    }

    private static String flood() {
        StringBuilder b = new StringBuilder("Report line\n");
        String[] openers = {"Yesterday", "Today", "However", "Meanwhile", "Afterwards", "Previously",
                "Subsequently", "Initially", "Finally", "Additionally"};
        for (int i = 0; i < 6; i++) {
            for (String opener : openers) {
                b.append(opener).append(i).append(" the run failed. ");
            }
        }
        // The precise identifiers and the underscore surfaces come LAST, after the flood, so
        // leftover TYPE_NAME slots cannot reach them in first-appearance order.
        return b.append("Then .placeOrder( failed and findByCustomerId returned null, "
                + "MAX_RETRY_COUNT exceeded, getFoo_bar broke").toString();
    }

    @Test
    void deduplicatesCaseInsensitivelyKeepingTheFirstSurface() {
        // "First surface wins" is unchanged and is still the contract. What feature 391 changed is
        // WHICH surface is first: CAMEL_CASE now runs ahead of TYPE_NAME, so on a text carrying
        // both casings the lower-camel spelling is the one kept. Before 391 this returned
        // "OrderService".
        //
        // Recorded as a consequence rather than discovered later: the reorder that stops TYPE_NAME
        // flooding the term budget necessarily moves this tie-break too, because de-duplication is
        // case-insensitive by design (384) and only one spelling can survive. The aggregate effect
        // is a ranking question, and the pinned-slice gate is what answers it.
        List<String> terms = QueryIdentifierExtractor.extract("OrderService then orderService again");
        assertThat(terms).containsExactly("orderService");
    }

    @Test
    void dropsStoplistTermsThatNameNoCode() {
        // Both families: English scaffolding, and Java vocabulary common enough to flood a corpus.
        assertThat(QueryIdentifierExtractor.extract(
                "This Exception is a String Object in the List Map after Test"))
                .isEmpty();
    }

    @Test
    void dropsTermsShorterThanThreeCodePoints() {
        assertThat(QueryIdentifierExtractor.extract("Ab and Xy failed in OrderService"))
                .containsExactly("OrderService");
    }

    @Test
    void capsTheTermListAtMaxTerms() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < QueryGuardBounds.MAX_TERMS + 25; i++) {
            text.append("UniqueTypeName").append(i).append(' ');
        }
        List<String> terms = QueryIdentifierExtractor.extract(text.toString());
        assertThat(terms).hasSize(QueryGuardBounds.MAX_TERMS);
        assertThat(terms.get(0)).isEqualTo("UniqueTypeName0");
    }

    @Test
    void theTermCapIsGlobalNotPerRecogniser() {
        // capsTheTermListAtMaxTerms draws every term from ONE recogniser, so it would stay green
        // under a per-recogniser cap of MAX_TERMS — five times the intended bound. This spreads the
        // terms across all five so only a shared counter can hold the total.
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            text.append("com.example.pkg.FqnType").append(i).append(' ')
                .append("FileName").append(i).append(".java ")
                .append("TypeName").append(i).append(' ')
                .append(".callReceiver").append(i).append("( ")
                .append("camelCaseTerm").append(i).append(' ');
        }
        assertThat(QueryIdentifierExtractor.extract(text.toString()))
                .hasSize(QueryGuardBounds.MAX_TERMS);
    }

    @Test
    void isDeterministicAcrossInvocations() {
        String text = "com.example.a.Alpha Beta.java GammaDelta .epsilon( zetaEta";
        assertThat(QueryIdentifierExtractor.extract(text))
                .isEqualTo(QueryIdentifierExtractor.extract(text));
    }

    @Test
    void returnsNothingForEmptyOrNullText() {
        assertThat(QueryIdentifierExtractor.extract(null)).isEmpty();
        assertThat(QueryIdentifierExtractor.extract("")).isEmpty();
    }

    @Test
    void returnsNothingForProseWithNoIdentifiers() {
        assertThat(QueryIdentifierExtractor.extract(
                "the order does not appear on the invoice after checkout")).isEmpty();
    }

    @Test
    void terminatesOnOneUnbrokenTokenOfFourThousandCodePoints() {
        String monster = "A" + "b".repeat(3999);
        List<String> terms = QueryIdentifierExtractor.extract(monster);
        assertThat(terms).containsExactly(monster);
    }

    @Test
    void isLinearOnTheInputThatActuallyBacktracks() {
        // THE TERMINATOR IS THE TEST. An earlier version of this used `!`, which is not a word
        // character, so the trailing \b held, the match succeeded at position 0, and nothing ever
        // backtracked — 1 ms at any size, green for the wrong reason, while the real defect sat
        // untouched behind a single character.
        //
        // Java's \b is ASCII-\w, so `_` IS a word character: a run of letters ending in `_` fails
        // the boundary at every start position. On the pre-fix TYPE_NAME that cost 301 ms at 6,402
        // characters and 6,330 ms at 25,602 — quadratic, on input any caller can paste.
        // BOTH CASINGS. The first version used only "A"+"aA"...: uppercase-starting input never
        // reaches CAMEL_CASE's leading \p{Ll}, so it exercised TYPE_NAME alone and stayed green
        // while the sibling carried the identical defect. The first character is as much the test
        // as the terminator is.
        for (String lead : new String[]{"A", "a"}) {
            for (int length : new int[]{6402, 25602}) {
                String adversarial = lead + ("A".equals(lead) ? "aA" : "Aa").repeat((length - 2) / 2) + "_";
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                        java.time.Duration.ofSeconds(2),
                        () -> assertThat(QueryIdentifierExtractor.extract(adversarial)).isEmpty(),
                        "extraction must stay linear on a " + lead + "-leading run terminated by a "
                                + "word character");
            }
        }
        // And the succeeding case stays fast too, so the fix did not trade one shape for another.
        String succeeds = "A" + "aA".repeat(12800) + "!";
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(2),
                () -> assertThat(QueryIdentifierExtractor.extract(succeeds)).hasSize(1));
    }

    @Test
    void theFlattenedTypeNamePatternRecognisesEverythingTheAlternationDid() {
        // The quadratic pattern was removed by SIMPLIFYING it, not by bounding it, so the risk is a
        // silent recall loss rather than a slowdown. These are the shapes the alternation was
        // written for; all of them must still be found.
        assertThat(QueryIdentifierExtractor.extract("HTTPServer handles it")).containsExactly("HTTPServer");
        assertThat(QueryIdentifierExtractor.extract("the ABCDef case")).containsExactly("ABCDef");
        assertThat(QueryIdentifierExtractor.extract("Zz9 identifier")).containsExactly("Zz9");
        assertThat(QueryIdentifierExtractor.extract("OrderServiceImplFactory"))
                .containsExactly("OrderServiceImplFactory");
        assertThat(QueryIdentifierExtractor.extract("注文 OrderService")).containsExactly("OrderService");
    }

    @Test
    void doesNotFailOnTextOutsideTheIdentifierAlphabet() {
        // Non-Latin prose carries no Java identifiers; the recognisers must decline it, not throw.
        assertThat(QueryIdentifierExtractor.extract(
                "注文が請求書に表示されない — OrderService"))
                .containsExactly("OrderService");
    }

    @Test
    void treatsASupplementaryPlaneRunAsOneUninterestingToken() {
        String astral = "𝐀".repeat(50) + " OrderService";
        assertThat(QueryIdentifierExtractor.extract(astral)).contains("OrderService");
    }
}
