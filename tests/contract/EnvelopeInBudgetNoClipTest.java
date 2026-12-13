package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T013a, FR-006/FR-002b/FR-002c): a response inside the budget is left entirely alone,
 * and when one is not, the un-shortenable carrier is funded first -- asserted through the read model
 * rather than against the helper.
 *
 * <p>Note what is NOT here: planning specified a 512-byte "half-share" with {@code min(need, share)}.
 * That is prefix truncation, which the final design forbids, so no such constant exists. An earlier
 * version of this class was framed around it.
 *
 * <h2>The gap this closes</h2>
 *
 * <p>{@code EnvelopeEchoBoundsTest} proves the arithmetic in isolation and
 * {@code EnvelopeEchoByteIdentityTest} pins the identity poles -- but every one of those poles has a
 * {@code followupQuery} far below the half-share, so an unconditional 512-byte ceiling would sail
 * through both. The wiring is where it would go wrong: the two carriers are built at two separate
 * construction sites, and the first could cap itself before the second's need is known.
 *
 * <p>So this test finds a response whose {@code followupQuery} is ABOVE the half-share while the
 * aggregate is still inside the budget, and requires that nothing is clipped. It is the only oracle
 * in the suite that can fail on that mistake.
 */
class EnvelopeInBudgetNoClipTest {

    @TempDir
    Path projectRoot;

    /**
     * Two plain lowercase words that genuinely occur in the fixture corpus, repeated.
     *
     * <p>Repetition is what makes this shape work. The issued token list is a SET, so a long query
     * built from two repeated words expands to two entries however long it gets -- the expansion
     * carrier stays tiny while the followup echo grows with the query. That is the only shape in
     * which the followup echo can sit above the half-share while the aggregate still fits, which is
     * exactly the window an always-on ceiling would clip and a clip-time split would not.
     *
     * <p>The term is one that matches MORE than a full page on purpose. Two earlier drafts failed
     * here for reasons that had nothing to do with the bound: nonsense words matched nothing, and
     * corpus words that matched only 66 of 300 artifacts left the page short of {@code maxResults},
     * so {@code hasMore} was false, no {@code followupQuery} was emitted, and the test measured zero
     * bytes. A window test needs the window to exist before it can assert anything about it.
     *
     * <p>Measured on this fixture at 600 characters: followup echo 655 bytes (above the 512
     * half-share), expansion 244, aggregate 899 (inside the 1,024 budget).
     */
    private static String plainWordQuery(int chars) {
        StringBuilder b = new StringBuilder();
        while (b.length() < chars) {
            b.append("OrderService ");
        }
        return b.substring(0, chars);
    }

    @Test
    void aShortQueryIsNeverClippedNoMatterHowSmallTheCallersBudgetIs() {
        // The regression this class exists for as much as the half-share one. An earlier version took
        // the no-clip decision against the PAGE-RELATIVE budget, so a response already over its byte
        // cap had zero left and clipped a 28-character query to the empty string. A pre-existing
        // envelope golden caught it; nothing in the 386 suite would have.
        //
        // The identity boundary is a property of the response's own shape -- is the unclipped echo
        // within the absolute budget -- not of what the caller passed for maxResponseSize. And the
        // clip would buy nothing anyway: a page in that state is over its cap by about a kilobyte of
        // envelope the row estimator never counted, which thirty bytes of echo cannot fix.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (int cap : new int[] {10_000_000, 40_000, 5_000, 1_000, 200}) {
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service,
                    "OrderService placeOrder invoice",
                    EnvelopeEchoBaselineFixture.controls("verbatim", cap));
            // Asserted, not guarded on. An earlier version wrapped the whole body in
            // `if (continuation != null && followupQuery != null)`, so a regression that DROPPED the
            // continuation at tight budgets -- exactly the FR-002a contract break -- turned all five
            // iterations green while asserting nothing.
            Object continuation = payload.get("continuation");
            assertThat(continuation)
                    .as("cap %d: the continuation must survive; dropping it is a contract break, "
                            + "not a clip", cap)
                    .isInstanceOf(Map.class);
            Map<?, ?> map = (Map<?, ?>) continuation;
            assertThat(map.get("followupQuery"))
                    .as("cap %d: and so must the follow-up guidance", cap)
                    .isNotNull();
            assertThat(String.valueOf(map.get("followupQuery")))
                    .as("cap %d: a short query keeps its whole echo", cap)
                    .contains("OrderService placeOrder invoice");
            assertThat(map.get("omittedQueryCharacters"))
                    .as("cap %d: and records no omission", cap)
                    .isNull();
        }
    }

    @Test
    void everyResponseWhoseRealEchoFitsTheBudgetIsLeftAlone() {
        // FR-006 stated as the implication it actually is, across the whole band rather than at one
        // hand-picked point: if the TRUE unclipped aggregate is within 1,024, the response must not
        // be clipped. Full stop.
        //
        // Two earlier versions of this test picked a single query length and asserted it was not
        // clipped. Both passed under the very over-charge they were named for, because the clip
        // decision is taken on MODELLED overheads while the test measures ACTUAL attributed bytes,
        // and the two do not move together -- so "within 16 bytes of the budget" in actual terms says
        // nothing about where the model's threshold falls.
        //
        // WHAT THIS TEST CAN AND CANNOT SHOW, measured rather than assumed. Sweeping the band states
        // the implication properly and holds. But re-adding a 16-byte margin to the identity sum as
        // a deliberate sabotage did NOT break it: on this fixture the model's threshold and the
        // actual 1,024-byte boundary do not sit close enough together for sixteen bytes to move any
        // length across. So the decision to keep clip-only costs out of the identity sum rests on
        // the principle -- nothing a response does not pay may decide whether it is clipped -- and
        // not on an observable failure here. Saying so beats implying this test proves more than it
        // does.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        Map<Integer, Integer> trueUnclipped = new java.util.LinkedHashMap<>();
        try {
            for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
                assertThat(EnvelopeEchoBoundsSeam.disable(boundId)).isTrue();
            }
            for (int chars = 200; chars <= 460; chars += 1) {
                trueUnclipped.put(chars, EnvelopeEchoBaselineFixture.aggregateEchoBytes(
                        EnvelopeEchoBaselineFixture.payload(
                                service, EnvelopeEchoBaselineFixture.queryOf(chars), "verbatim")));
            }
        } finally {
            EnvelopeEchoBoundsSeam.enableAll();
        }

        java.util.List<String> wronglyClipped = new java.util.ArrayList<>();
        int inBudget = 0;
        for (Map.Entry<Integer, Integer> e : trueUnclipped.entrySet()) {
            if (e.getValue() > 1024) {
                continue;
            }
            inBudget++;
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(e.getKey()), "verbatim");
            Object continuation = payload.get("continuation");
            if (continuation instanceof Map<?, ?> map
                    && map.get("omittedQueryCharacters") != null) {
                wronglyClipped.add(e.getKey() + " chars (real echo " + e.getValue() + " bytes)");
            }
        }

        assertThat(inBudget)
                .as("the sweep must contain lengths that are genuinely inside the budget, or the "
                        + "implication below is vacuously true")
                .isGreaterThan(10);
        assertThat(trueUnclipped.values().stream().anyMatch(v -> v > 1024))
                .as("...and lengths that are genuinely outside it, or the sweep never reaches the "
                        + "boundary this is about")
                .isTrue();
        assertThat(wronglyClipped)
                .as("these lengths fit the 1,024-byte budget unclipped and were clipped anyway, "
                        + "which means the identity decision is priced with bytes an unclipped "
                        + "response never pays")
                .isEmpty();
    }

    @Test
    void theCommandIsKeptWholeAndTheTokenListAbsorbsTheClip() {
        // The split ORDER, and the final review found it inverted. The follow-up is all-or-nothing --
        // a truncated query in a command string is a wrong command -- while the token list degrades
        // gracefully, entry by entry. So when only one of them can be paid for, the one that cannot
        // be partially saved must be funded first.
        //
        // The earlier implementation did the opposite: it dropped the follow-up unconditionally and
        // handed the whole remainder to the token list, so a 400-character query lost its entire
        // command while the shortenable carrier kept every byte it asked for.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(400);

        // The precondition, measured on the UNCLIPPED response. An earlier version asserted
        // `aggregate <= 1024` on the CLIPPED payload while its message claimed the unclipped one
        // exceeded the budget -- which is true of every clipped response by definition, so it merely
        // restated SC-002 and could not fail. The seam is what makes the real quantity visible.
        int unclipped;
        try {
            for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
                assertThat(EnvelopeEchoBoundsSeam.disable(boundId)).isTrue();
            }
            unclipped = EnvelopeEchoBaselineFixture.aggregateEchoBytes(
                    EnvelopeEchoBaselineFixture.payload(service, query, "verbatim"));
        } finally {
            EnvelopeEchoBoundsSeam.enableAll();
        }
        assertThat(unclipped)
                .as("this query must genuinely exceed the budget unclipped, or nothing is being "
                        + "allocated and the test is measuring the no-clip path")
                .isGreaterThan(1024);

        Map<String, Object> payload =
                EnvelopeEchoBaselineFixture.payload(service, query, "verbatim");

        Object continuation = payload.get("continuation");
        assertThat(continuation).isInstanceOf(Map.class);
        String followup = String.valueOf(((Map<?, ?>) continuation).get("followupQuery"));
        assertThat(followup)
                .as("the command survives whole -- it is the carrier that cannot be partly saved")
                .isEqualTo("search '" + query + "' --cursor <pageInfo.cursor>");
        assertThat(((Map<?, ?>) continuation).get("omittedQueryCharacters"))
                .as("and nothing was withheld from it")
                .isNull();

        // The token list is what pays, and it says so.
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        assertThat(patch)
                .as("the shortenable carrier absorbs the clip, which is what it is able to do")
                .containsKey("omittedCount");
    }

    @Test
    void aLargeEchoIsLeftWholeWhenTheAggregateFits() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload =
                EnvelopeEchoBaselineFixture.payload(service, plainWordQuery(600), "verbatim");

        int followup = EnvelopeEchoBaselineFixture.followupQueryBytes(payload);
        int aggregate = EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload);

        // Preconditions asserted, not assumed. If the fixture drifts out of this window the test
        // fails loudly instead of passing while measuring the wrong regime. The threshold is "more
        // than half the budget" simply because that is a substantial echo -- there is no half-share
        // constant in the code, and an earlier version of this class was framed as though there were.
        assertThat(followup)
                .as("the echo must be a substantial share of the budget for this to mean anything")
                .isGreaterThan(512);
        assertThat(aggregate)
                .as("...while the aggregate still fits, so nothing is due to be clipped")
                .isLessThanOrEqualTo(1024);

        Object continuation = payload.get("continuation");
        assertThat(((Map<?, ?>) continuation).get("omittedQueryCharacters"))
                .as("an always-on half-share ceiling would have clipped this and recorded an omission")
                .isNull();
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        if (hint != null) {
            @SuppressWarnings("unchecked")
            Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
            assertThat(patch).doesNotContainKey("omittedCount");
        }
    }
}
