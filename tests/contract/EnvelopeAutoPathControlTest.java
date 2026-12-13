package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T025, SC-006): the anti-vacuity control -- a record of which surface this feature
 * fixed and which one somebody else had already fixed.
 *
 * <h2>Why this class exists</h2>
 *
 * <p>ROADMAP #279 proposes one gate and calls it the single test that "would have caught this entire
 * defect class": sweep 800 to 4,000 query characters on the default path and require growth under
 * 10%. Measured on the unchanged tree, that sweep is <strong>+3.8%</strong> -- it passes green
 * before a line of this feature exists, because feature 384 caps the executed query at 1,000 code
 * points and the {@code auto} path has been flat above that ever since.
 *
 * <p>So a green {@code auto} sweep is evidence about feature 384, not about this one. Recording that
 * here is what stops a future reader pointing at it as proof of 386.
 *
 * <h2>Why the +3.8% figure is NOT asserted</h2>
 *
 * <p>Because it is a pre-change measurement and this feature legitimately changes it: after the
 * clip, the 800-character {@code auto} pole sits inside the live 0-1,000 band and IS clipped. Pinning
 * +3.8% as a live expectation would go red on a correct build. The number lives in
 * {@code measurement/auto-path-precontrol.md} as history; what is asserted here is the invariant
 * that survives the change.
 */
class EnvelopeAutoPathControlTest {

    @TempDir
    Path projectRoot;

    @AfterEach
    void restore() {
        EnvelopeEchoBoundsSeam.enableAll();
    }

    @Test
    void theAutoPathIsFlatAboveOneThousandCharactersEvenWithEveryBoundOfThisFeatureOff() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
            assertThat(EnvelopeEchoBoundsSeam.disable(boundId)).isTrue();
        }
        assertThat(EnvelopeEchoBoundsSeam.enabledCount())
                .as("no bound of this feature may still be active, or the control is asserting THIS "
                        + "feature's work and calling it 384's")
                .isZero();

        int at2000 = total(service, 2000);
        int at4000 = total(service, 4000);
        assertThat(at4000)
                .as("with every 386 bound disabled the auto path is STILL flat above 1,000 "
                        + "characters -- feature 384 bounds it, not this feature (%d vs %d)",
                        at2000, at4000)
                .isEqualTo(at2000);
    }

    @Test
    void theSameQueryOnAnUnreducingEntryIsNotFlatWithoutThisFeature() {
        // And this is what makes the line above a statement about 384 rather than about nothing being
        // wrong anywhere. Under `verbatim` there is no upstream guard, so with 386's bounds off the
        // response grows with the query -- the defect, still there, on the surface 386 actually fixes.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
            assertThat(EnvelopeEchoBoundsSeam.disable(boundId)).isTrue();
        }
        int at2000 = totalVerbatim(service, 2000);
        int at4000 = totalVerbatim(service, 4000);
        assertThat(at4000)
                .as("the unguarded entry is the one this feature fixes (%d -> %d)", at2000, at4000)
                .isGreaterThan(at2000 + 1000);
    }

    private static int total(RetrievalService service, int chars) {
        return size(service, chars, "auto");
    }

    private static int totalVerbatim(RetrievalService service, int chars) {
        return size(service, chars, "verbatim");
    }

    private static int size(RetrievalService service, int chars, String mode) {
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(chars), mode);
        return EnvelopeEchoBaselineFixture.bytes(payload);
    }
}
