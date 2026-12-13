package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T024, SC-007/TQ-006): every bound is shown to be capable of failing.
 *
 * <p>A guard that cannot fail is the false green it exists to prevent. Each of the three bounds is
 * switched off ON ITS OWN here -- a single all-off switch would let a bound that does no work ride
 * along on its neighbours' effect and still look proven.
 *
 * <p>Each control also runs where its bound actually BINDS, which is not the same fixture for all
 * three. At {@code maxResponseSize = 40,000} the remaining term does not bind at all -- the absolute
 * cap does -- so disabling {@code remaining_clamp} there would change nothing, and the control would
 * either fail for the wrong reason or get "fixed" into vacuity. It runs on the tight-budget fixture
 * instead.
 */
class EnvelopeEchoNegativeControlTest {

    @TempDir
    Path projectRoot;

    /** The tight cap where what is left of the page, not the absolute cap, is the binding term. */
    private static final int TIGHT_CAP = 36_000;

    @AfterEach
    void restore() {
        EnvelopeEchoBoundsSeam.enableAll();
    }

    private Map<String, Object> payload(RetrievalService service, int cap) {
        return EnvelopeEchoBaselineFixture.payload(service,
                EnvelopeEchoBaselineFixture.queryOf(4000),
                EnvelopeEchoBaselineFixture.controls("verbatim", cap));
    }

    @Test
    void disablingTheFollowupEchoBoundMakesTheFollowupQueryGrowAgain() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        int bounded = EnvelopeEchoBaselineFixture.followupQueryBytes(payload(service, 10_000_000));

        assertThat(EnvelopeEchoBoundsSeam.disable(EnvelopeEchoBoundsSeam.FOLLOWUP_ECHO))
                .as("the seam must recognise this id, or the control disables nothing and then "
                        + "observes a bound that was never switched off still working")
                .isTrue();
        int unbounded = EnvelopeEchoBaselineFixture.followupQueryBytes(payload(service, 10_000_000));

        assertThat(unbounded)
                .as("with the bound off the echo returns to roughly one byte per query character")
                .isGreaterThan(bounded * 3);
    }

    @Test
    void disablingTheExpansionBoundMakesTheTokenListGrowAgain() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        int bounded = EnvelopeEchoBaselineFixture.expansionEntryBytes(payload(service, 10_000_000));

        assertThat(EnvelopeEchoBoundsSeam.disable(EnvelopeEchoBoundsSeam.EXPANSION_ENTRIES)).isTrue();
        int unbounded = EnvelopeEchoBaselineFixture.expansionEntryBytes(payload(service, 10_000_000));

        assertThat(unbounded).isGreaterThan(bounded * 3);
    }

    @Test
    void disablingTheRemainingClampMakesTheEchoIgnoreTheCallersBudget() {
        // Run where the remaining term BINDS. On a generous page it does not, and this control would
        // measure the absolute cap under a different name.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        int bounded = EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload(service, TIGHT_CAP));

        assertThat(EnvelopeEchoBoundsSeam.disable(EnvelopeEchoBoundsSeam.REMAINING_CLAMP)).isTrue();
        int unbounded = EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload(service, TIGHT_CAP));

        assertThat(unbounded)
                .as("with the clamp off only the absolute cap is left, so the echo grows back")
                .isGreaterThan(bounded);
        assertThat(unbounded).isLessThanOrEqualTo(1024);
    }

    @Test
    void eachBoundIsDisabledIndividuallyAndTheSeamAccumulates() {
        // The shape feature 385 got wrong: a REPLACING disabled-set means this loop ends with exactly
        // one bound off, and any control built on "all bounds disabled" then asserts something else.
        for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
            assertThat(EnvelopeEchoBoundsSeam.disable(boundId)).isTrue();
        }
        assertThat(EnvelopeEchoBoundsSeam.enabledCount())
                .as("all three bounds must be off at once for an all-off control to mean anything")
                .isZero();
    }
}
