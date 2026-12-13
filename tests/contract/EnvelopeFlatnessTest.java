package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T008, SC-001/SC-002/SC-003): the headline claim -- a search response's size stops
 * growing with the length of the query.
 *
 * <h2>Why this runs under {@code verbatim}</h2>
 *
 * <p>Because that is the mode where the defect is live. Feature 384 caps the executed query at 1,000
 * code points on the default {@code auto} path, so an {@code auto} sweep from 800 to 4,000
 * characters is already flat at +3.8% on the UNCHANGED tree -- which is exactly the gate ROADMAP
 * #279 proposed and called the one test that "would have caught this entire defect class". It would
 * not have. Asserting flatness there would pass before this feature existed and prove nothing about
 * it. {@code EnvelopeAutoPathControlTest} records that separately, as a control.
 */
class EnvelopeFlatnessTest {

    @TempDir
    Path projectRoot;

    private static final int[] SWEEP = {200, 400, 800, 1200, 2000, 3000, 4000};

    @Test
    void theResponseDoesNotGrowWithQueryLength() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        Map<Integer, Integer> totals = new LinkedHashMap<>();
        for (int chars : SWEEP) {
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(chars), "verbatim");
            // Feature 407: measured with the hoist undone (see unhoistedBytes). Over hoisted rows this
            // sweep read +8.2% purely because the 200/400 pages hoist ~10 KB and the 800+ pages ~7 KB
            // -- the non-data envelope was byte-identical before and after that change.
            totals.put(chars, EnvelopeEchoBaselineFixture.unhoistedBytes(payload));
        }

        int small = totals.get(200);
        int large = totals.get(4000);
        // One-sided on purpose. `data` shrinks by about 1,027 bytes (-2.9%) across this same sweep
        // all by itself, because a longer query matches rows carrying shorter explanations -- and
        // FR-008 forbids touching rows. A two-sided "changes by less than 2%" band would therefore be
        // unsatisfiable by any correct fix. Measured before the change: +18.6%.
        double growth = (large - small) / (double) small;
        assertThat(growth)
                .as("total serialized growth 200 -> 4,000 chars (was +18.6%%); totals were %s", totals)
                .isLessThanOrEqualTo(0.02);
    }

    @Test
    void theEchoStaysInsideItsBudgetAtEveryQueryLength() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Integer> echo = new LinkedHashMap<>();
        for (String mode : new String[] {"auto", "verbatim"}) {
            for (int chars : SWEEP) {
                Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                        service, EnvelopeEchoBaselineFixture.queryOf(chars), mode);
                int bytes = EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload);
                // Keyed by mode AND length: an earlier version keyed on length alone, so the `auto`
                // measurements were silently overwritten by the `verbatim` ones and the map reported
                // half of what it claimed.
                echo.put(mode + "@" + chars, bytes);
                assertThat(bytes)
                        .as("SC-002: aggregate attributed echo at %d chars, mode %s (was 8,348 at "
                                + "4,000 verbatim)", chars, mode)
                        .isLessThanOrEqualTo(1024);
            }
        }
        assertThat(echo.get("verbatim@4000"))
                .as("the top of the sweep must be genuinely bounded").isPositive();
    }

    @Test
    void theClipUsesTheBudgetItWasGivenRatherThanArbitrarilyLess() {
        // THE MISSING HALF, and the final review was right that its absence made the whole suite
        // one-sided. Every other echo assertion is an upper bound, so raising OMISSION_RESERVE to
        // 600, or handing the token list a quarter of the budget instead of the remainder, would
        // make all of them pass MORE easily. An over-clip is a silent loss of the guidance US2 says
        // must keep guiding, and nothing would have reported it.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(4000), "verbatim");

        int aggregate = EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload);
        assertThat(aggregate)
                .as("a query with far more expansion than the budget can hold must SPEND that "
                        + "budget, not a fraction of it")
                .isBetween(820, 1024);

        // And the token list is the part that has to survive: an agent is told to re-issue one of
        // these terms, so a list clipped to one or two entries is guidance in name only.
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        @SuppressWarnings("unchecked")
        java.util.List<String> retained = (java.util.List<String>) patch.get("querySearched");
        assertThat(retained)
                .as("the retained terms must be a usable list, not a token or two")
                .hasSizeGreaterThan(20);
    }

    @Test
    void aResponseStaysWithinTheCallersByteBudgetAtFortyThousand() {
        // SC-003, and the ONLY place payload-vs-cap is asserted. It holds here because there is
        // measured slack at 40,000. It is NOT asserted where the remaining term binds: the non-echo
        // envelope is roughly 1.1 KB and the row estimator counts the whole envelope as two bytes, so
        // in that regime the payload exceeds the cap by that amount however well the echo is clipped.
        // FR-010 says so explicitly, and EnvelopeSmallBudgetTest asserts the echo instead.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (int chars : SWEEP) {
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service,
                    EnvelopeEchoBaselineFixture.queryOf(chars),
                    EnvelopeEchoBaselineFixture.controls("verbatim", 40_000));
            assertThat(EnvelopeEchoBaselineFixture.bytes(payload))
                    .as("payload at %d chars against a 40,000-byte cap (was 42,111 at 4,000)", chars)
                    .isLessThanOrEqualTo(40_000);
        }
    }
}
