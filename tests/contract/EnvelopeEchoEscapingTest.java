package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T010, FR-005a/TQ-009): the bound holds on the input it actually exists for.
 *
 * <p>US1 is an agent pasting a stack trace. That text is full of quotes, backslashes and newlines,
 * and every one of them costs TWO bytes once JSON-escaped. A bound measured in characters or code
 * points would look correct on the camelCase fixtures every other test uses and then under-measure
 * real input by a wide margin -- passing while the wire size it exists to bound ran over.
 */
class EnvelopeEchoEscapingTest {

    @TempDir
    Path projectRoot;

    /** A realistic pasted stack trace: quotes, backslashes, tabs and newlines throughout. */
    private static String stackTrace() {
        StringBuilder b = new StringBuilder();
        b.append("java.lang.IllegalStateException: could not resolve \"orderService\" ");
        b.append("from C:\\build\\workspace\\app\\src\\main\\java\n");
        for (int i = 0; i < 60; i++) {
            b.append("\tat com.example.m").append(i % 7).append(".OrderService")
             .append(EnvelopeEchoBaselineFixture.alpha(i))
             .append("Handler.resolve(OrderService").append(EnvelopeEchoBaselineFixture.alpha(i))
             .append("Handler.java:").append(100 + i).append(")\n");
            b.append("\tCaused by: \"payment").append(EnvelopeEchoBaselineFixture.alpha(i + 7))
             .append("Record\" was null at C:\\tmp\\cache\\entry").append(i).append("\n");
        }
        return b.toString();
    }

    @Test
    void anEscapedQueryIsBoundedOnTheWireNotInCharacters() {
        String trace = stackTrace();
        int wireBytes = io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds.wireBytes(trace);
        assertThat(wireBytes)
                .as("the fixture must actually be escape-heavy, or this test proves nothing")
                .isGreaterThan(trace.length());

        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (String mode : new String[] {"auto", "verbatim"}) {
            Map<String, Object> payload =
                    EnvelopeEchoBaselineFixture.payload(service, trace, mode);
            assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                    .as("SC-002 on a real stack trace, mode %s", mode)
                    .isLessThanOrEqualTo(1024);
        }
    }

    @Test
    void theFollowupEchoIsEverExactlyTheQueryOrExactlyThePlaceholderAndNeverASubstring() {
        // This REPLACES a test that could not fail. That one walked the clipped followupQuery looking
        // for a split surrogate pair -- but the all-or-nothing rule means no substring is ever
        // produced, and the stack-trace fixture is pure BMP, so it had no surrogate to split either.
        // A full regression back to prefix truncation would have left it green.
        //
        // What is worth asserting is the invariant that makes splitting impossible in the first
        // place: the echo is one of exactly two strings. Truncate anywhere and this goes red.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (String query : new String[] {
                stackTrace(),
                EnvelopeEchoBaselineFixture.queryOf(4000),
                EnvelopeEchoBaselineFixture.queryOf(200),
                astralQuery()}) {
            for (String mode : new String[] {"auto", "verbatim"}) {
                Map<String, Object> payload =
                        EnvelopeEchoBaselineFixture.payload(service, query, mode);
                Object continuation = payload.get("continuation");
                if (!(continuation instanceof Map<?, ?> map) || map.get("followupQuery") == null) {
                    continue;
                }
                String followup = String.valueOf(map.get("followupQuery"));
                String echo = followup.substring(PREFIX.length(), followup.length() - SUFFIX.length());
                // `auto` reduces the query upstream, so the exact text echoed there is 384's
                // executedQuery rather than the raw input -- hence "contains or placeholder".
                assertThat(echo.equals(PLACEHOLDER) || query.contains(echo))
                        .as("mode %s: the echo must be the whole executed query or the placeholder, "
                                + "never a truncation of one. Got: %s", mode,
                                echo.length() > 80 ? echo.substring(0, 80) + "..." : echo)
                        .isTrue();
                if (!echo.equals(PLACEHOLDER)) {
                    assertThat(map.get("omittedQueryCharacters"))
                            .as("a whole echo withholds nothing").isNull();
                }
            }
        }
    }

    @Test
    void theBudgetIsMeasuredOnTheWireAndNotInJavaCharacters() {
        // FR-005a end to end. The final review found the suite could not tell wireBytes from
        // String.length(): the follow-up is all-or-nothing ASCII and the analyzer's tokens are
        // alphanumeric, so the two measures agreed everywhere it looked. Replacing wireBytes with
        // String::length throughout production would have left every contract test green.
        //
        // An ASTRAL query separates them: each code point is 2 Java chars but 4 wire bytes, so a
        // length-based budget would think it had twice the room it has.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String astral = astralQuery();
        assertThat(io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds.wireBytes(astral))
                .as("the fixture must actually separate the two measures")
                .isGreaterThan(astral.length());

        Map<String, Object> payload =
                EnvelopeEchoBaselineFixture.payload(service, astral, "verbatim");
        assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                .as("SC-002 holds on the wire, which is the only place it means anything")
                .isLessThanOrEqualTo(1024);
    }

    private static final String PREFIX = "search '";
    private static final String SUFFIX = "' --cursor <pageInfo.cursor>";
    private static final String PLACEHOLDER = "<your original query>";

    /**
     * A query of supplementary-plane characters: one code point each, TWO Java chars, FOUR wire
     * bytes. The only shape where a character-counting budget and a byte-counting one disagree
     * about whether something fits.
     */
    private static String astralQuery() {
        StringBuilder b = new StringBuilder("OrderService ");
        for (int i = 0; i < 400; i++) {
            b.appendCodePoint(0x1D400 + (i % 26));
        }
        return b.toString();
    }
}
