package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T011, FR-002/FR-002a/FR-010): the regime where the caller's remaining budget binds
 * before the absolute cap.
 *
 * <h2>What this test deliberately does NOT assert</h2>
 *
 * <p>It does not assert that the serialized payload fits {@code maxResponseSize}. In this regime it
 * cannot, and no amount of echo clipping would make it. The non-echo envelope is roughly 1.1 KB, and
 * the row estimator that decides the page counts the ENTIRE envelope as two bytes
 * ({@code ResponseEstimator.ENVELOPE_BASE}), so the overrun is that 1.1 KB whatever the echo does.
 * FR-010 says exactly this and forbids payload-versus-cap as the criterion; the estimator's
 * blindness is filed as its own roadmap row, on the strength of feature 083's standing decision that
 * the core byte estimate stays structural so MCP and CLI remain parity-capable.
 *
 * <p>So the assertion here is the one the feature can actually honour: the ECHO fits the effective
 * budget. {@code EnvelopeFlatnessTest} keeps payload-versus-cap at 40,000, where there is slack.
 *
 * <h2>Why {@code verbatim}</h2>
 *
 * <p>Because {@code queryReduction} is absent there. FR-004 forbids clipping it, so under
 * {@code auto} a cap small enough to bind could be overrun by that single field alone -- and a
 * perfectly correct echo clamp would go red for a reason that has nothing to do with it.
 */
class EnvelopeSmallBudgetTest {

    @TempDir
    Path projectRoot;

    /**
     * Small enough that what is left of the page, not the absolute cap, is what bounds the echo.
     *
     * <p>Measured on this fixture at 4,000 query characters: the echo is 947 bytes at an effectively
     * unlimited cap (already inside the 1,024 absolute budget) and 262 bytes here. Since the absolute
     * cap was not binding at the top, the only thing that can have produced the reduction is the
     * remaining term -- which is what makes this the right fixture for that bound's negative control.
     */
    private static final int TIGHT_CAP = 36_000;

    private int echoAt(RetrievalService service, int cap) {
        return EnvelopeEchoBaselineFixture.aggregateEchoBytes(EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(4000),
                EnvelopeEchoBaselineFixture.controls("verbatim", cap)));
    }

    @Test
    void whatIsLeftOfThePageBoundsTheEchoMoreTightlyThanTheAbsoluteCap() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        int generous = echoAt(service, 10_000_000);
        int tight = echoAt(service, TIGHT_CAP);

        // The argument, in two assertions. First: at an unlimited cap the ABSOLUTE budget is already
        // the thing binding, and it is satisfied.
        assertThat(generous)
                .as("the absolute budget binds at an unlimited cap")
                .isLessThanOrEqualTo(1024);
        // Second: the echo shrinks further under a tight cap. Nothing but the remaining term can
        // account for that, since the absolute cap has not changed. This is deliberately stated as a
        // comparison rather than by recomputing `maxResponseSize - rowEstimate` in the test: the row
        // measure production uses is not the one the response reports, and a test that reconstructed
        // the arithmetic would be asserting its own model instead of the behaviour.
        assertThat(tight)
                .as("the remaining term must bind more tightly than the absolute cap (was %d at an "
                        + "unlimited cap)", generous)
                .isLessThan(generous);
    }

    @Test
    void thePointerSurvivesEvenWhenThereIsAlmostNoRoomForTheEcho() {
        // FR-002a: at a budget this tight the correct outcome is a carrier with its echo cut back and
        // its pointer intact. Dropping the field would be a contract break, not a clip -- and it
        // would take the agent's route to the next page with it.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service,
                EnvelopeEchoBaselineFixture.queryOf(4000),
                EnvelopeEchoBaselineFixture.controls("verbatim", TIGHT_CAP));

        Object continuation = payload.get("continuation");
        assertThat(continuation).as("continuation must not be dropped").isInstanceOf(Map.class);
        String followup = String.valueOf(((Map<?, ?>) continuation).get("followupQuery"));
        assertThat(followup).contains("--cursor").contains("pageInfo.cursor");
        assertThat(EnvelopeEchoBaselineFixture.expansionHint(payload))
                .as("the expansion hint must still be present, even if it retained little")
                .isNotNull();
    }
}
