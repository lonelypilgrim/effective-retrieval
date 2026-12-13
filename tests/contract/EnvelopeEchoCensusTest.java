package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T009, FR-003/TQ-008): an executable census over EVERY top-level response key, so a
 * carrier that scales with the query cannot be added later without a red test.
 *
 * <h2>Why a census at all</h2>
 *
 * <p>Because the roadmap row's roster was incomplete and nothing caught it. The row named two
 * carriers; a third, {@code queryReduction}, had been added by feature 384 in the meantime. A roster
 * written by hand goes stale the moment somebody adds a field, which is exactly how this defect
 * class reproduces itself.
 *
 * <h2>Why SLOPE and not "nothing grew"</h2>
 *
 * <p>An any-growth rule would go red on a CORRECT clip. Between an unclipped 200-character pole and
 * a clipped 4,000-character one, {@code continuation} and {@code refinementHints} legitimately
 * differ -- the clipped one carries omission keys the unclipped one does not -- and the omission
 * integers themselves gain bytes as they gain digits. So the census measures the RATE of growth
 * between two poles that are both clipped, where a bounded carrier is flat to within a few bytes of
 * digit-width noise and an unbounded one runs at about 1.0 byte per query character.
 */
class EnvelopeEchoCensusTest {

    @TempDir
    Path projectRoot;

    /**
     * Keys allowed to vary with the query, each for a stated and checked reason.
     *
     * <ul>
     *   <li>{@code data} -- row content. Different queries match rows with different explanation
     *       lengths, and it SHRINKS across the sweep. FR-008 forbids touching it.
     *   <li>{@code queryReduction} -- FR-004's recorded exclusion: feature 384's factual report of
     *       what actually ran, already bounded by that feature's 1,000-code-point output cap, and
     *       clipping it would make the report inaccurate. Its own bound is asserted separately by
     *       {@code EnvelopeQueryReductionBoundTest}, because an allowlist entry alone would not
     *       catch unbounded growth in it.
     * </ul>
     */
    private static final Set<String> ALLOWLIST = Set.of("data", "queryReduction");

    /** Bytes per query character. A bounded carrier sits at ~0; an unbounded one at ~1.0. */
    private static final double MAX_SLOPE = 0.01;

    @Test
    void noTopLevelKeyGrowsWithQueryLength() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);

        // BOTH modes. Note the asymmetry, because it bears on what this census can prove: on `auto`
        // the two payloads are byte-identical above 1,000 characters (feature 384 caps the executed
        // query), so every key's delta is zero by construction and that arm cannot surface an
        // offender. The `verbatim` arm is the one with discriminating power, and
        // theCensusIsNotVacuous exercises only that one.
        for (String mode : new String[] {"auto", "verbatim"}) {
            Map<String, Object> low = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(2000), mode);
            Map<String, Object> high = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(4000), mode);

            Set<String> keys = new LinkedHashSet<>(low.keySet());
            keys.addAll(high.keySet());

            Map<String, Double> offenders = new LinkedHashMap<>();
            for (String key : keys) {
                if (ALLOWLIST.contains(key)) {
                    continue;
                }
                int delta = EnvelopeEchoBaselineFixture.attributed(high, key)
                        - EnvelopeEchoBaselineFixture.attributed(low, key);
                double slope = delta / 2000.0;
                if (slope > MAX_SLOPE) {
                    offenders.put(key, slope);
                }
            }
            assertThat(offenders)
                    .as("keys growing with query length in mode %s (bytes per query character)", mode)
                    .isEmpty();
        }
    }

    @Test
    void theAllowlistIsCurrentlyMaskingNothing() {
        // TQ-008 claims the allowlist is the discriminator -- "queryReduction may grow up to 384's
        // cap and still pass". The final review showed that claim was untested, and in fact inert:
        // queryReduction is byte-identical at 2,000 and 4,000 (EnvelopeQueryReductionBoundTest pins
        // that), so deleting it from the allowlist would change nothing.
        //
        // Rather than leave an untested claim standing, this asserts the true state: BOTH allowlisted
        // keys are flat today, so the allowlist masks nothing and the census's power comes entirely
        // from the slope rule. If a future change made an allowlisted key start growing, this goes
        // red and the allowlist stops being a rubber stamp nobody checked.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (String mode : new String[] {"auto", "verbatim"}) {
            Map<String, Object> low = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(2000), mode);
            Map<String, Object> high = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(4000), mode);
            for (String key : ALLOWLIST) {
                double slope = (EnvelopeEchoBaselineFixture.attributed(high, key)
                        - EnvelopeEchoBaselineFixture.attributed(low, key)) / 2000.0;
                assertThat(slope)
                        .as("allowlisted key '%s' in mode %s is expected to be flat today; if it "
                                + "starts growing, the allowlist is hiding something", key, mode)
                        .isLessThanOrEqualTo(MAX_SLOPE);
            }
        }
    }

    @Test
    void theCensusIsNotVacuous() {
        // TQ-008: a census that cannot fail proves nothing. With the two carrier bounds switched off,
        // the very keys this census clears must go OVER the slope threshold -- which demonstrates the
        // census would catch a new uncapped query-scaled carrier rather than merely enumerating
        // today's keys.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        try {
            assertThat(EnvelopeEchoBoundsSeam.disable(EnvelopeEchoBoundsSeam.FOLLOWUP_ECHO)).isTrue();
            assertThat(EnvelopeEchoBoundsSeam.disable(EnvelopeEchoBoundsSeam.EXPANSION_ENTRIES)).isTrue();

            Map<String, Object> low = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(2000), "verbatim");
            Map<String, Object> high = EnvelopeEchoBaselineFixture.payload(
                    service, EnvelopeEchoBaselineFixture.queryOf(4000), "verbatim");

            double continuationSlope = (EnvelopeEchoBaselineFixture.attributed(high, "continuation")
                    - EnvelopeEchoBaselineFixture.attributed(low, "continuation")) / 2000.0;
            double hintsSlope = (EnvelopeEchoBaselineFixture.attributed(high, "refinementHints")
                    - EnvelopeEchoBaselineFixture.attributed(low, "refinementHints")) / 2000.0;

            assertThat(continuationSlope)
                    .as("with the bound off, continuation must scale at roughly 1 byte per character")
                    .isGreaterThan(MAX_SLOPE);
            assertThat(hintsSlope)
                    .as("with the bound off, the expansion hint must scale too")
                    .isGreaterThan(MAX_SLOPE);
        } finally {
            EnvelopeEchoBoundsSeam.enableAll();
        }
    }
}
