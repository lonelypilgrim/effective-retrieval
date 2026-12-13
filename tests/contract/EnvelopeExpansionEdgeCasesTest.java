package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T027): the two expansion edge cases, kept apart because an earlier draft of this task
 * merged them and the merged version contradicted FR-005b.
 *
 * <p>The distinction that matters: a query whose expansion EQUALS its whitespace split does not fire
 * the hint at all, so there is nothing there to clip. That is a different situation from a query
 * whose expansion fires and contains few very large entries, which is the case FR-005b's
 * whole-entry rule exists for. Stating one as the other made the spec's own example wrong.
 */
class EnvelopeExpansionEdgeCasesTest {

    @TempDir
    Path projectRoot;

    @Test
    void aQueryWhoseExpansionMatchesItsWhitespaceSplitFiresNoHintAndIsNotClipped() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service, "failed", "verbatim");

        assertThat(EnvelopeEchoBaselineFixture.expansionHint(payload))
                .as("nothing was expanded, so no expansion hint and nothing to clip")
                .isNull();
        assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                .isLessThanOrEqualTo(1024);
    }

    @Test
    void aBlankQueryTakesTheEmptyPathBeforeAnyBoundIsConsulted() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload =
                EnvelopeEchoBaselineFixture.payload(service, " ".repeat(4000), "verbatim");

        // A blank query returns no rows, so there is no continuation to inspect at all -- which is
        // the point, and is asserted rather than guarded on. An earlier version wrapped the omission
        // check in `if (continuation instanceof Map)`, so on this input it ran zero assertions and
        // the surviving one was true from the blank-query short-circuit regardless of any bound.
        assertThat(payload.get("continuation"))
                .as("a blank query is routed to the empty path before any bound is consulted, so "
                        + "there is no continuation and therefore nothing for a bound to clip")
                .isNull();
        assertThat(EnvelopeEchoBaselineFixture.expansionHint(payload)).isNull();
        assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                .as("and no echo bytes are spent at all")
                .isZero();
    }
}
