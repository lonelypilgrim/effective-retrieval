package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junitpioneer.jupiter.DefaultLocale;

/**
 * Feature 345 (T008, test A9 unit half) — the completeness value is a PINNED four-fraction-digit
 * decimal string with two honesty clamps, computed exactly once in core-api.
 *
 * <p>Everything here is asserted by exact string equality, never by numeric tolerance. The whole
 * point of R12 is that MCP and the CLI render one stored string rather than each formatting a
 * {@code double}: a tolerance assertion would pass for {@code "0.046"}, {@code "0.0458"} and
 * {@code "0,0458"} alike, which is the parity break FR-026 forbids.
 */
// The XML parser also consults the JVM locale without participating in Pioneer locks.
@io.effective.retrieval.core.api.testing.Sequential
class CompletenessSerializationTest {

    @Test
    void aRatioIsPublishedWithExactlyFourFractionDigits() {
        // The plan's worked example for the measured Liferay shape (12 of 262 files contributed).
        Completeness completeness = Completeness.of(12, 262, false);

        assertThat(completeness.value()).isEqualTo("0.0458");
        assertThat(completeness.numerator()).isEqualTo(12);
        assertThat(completeness.denominator()).isEqualTo(262);
        assertThat(completeness.partialWalk()).isFalse();
    }

    @Test
    void theBasisLabelIsOneExactToken() {
        // FR-020 / SC-004: the label names the FR-034 pair, and it is asserted by string equality so a
        // reworded label is a test failure rather than a silent contract change.
        assertThat(Completeness.of(12, 262, false).basisLabel())
                .isEqualTo("artifact_contributing_files_over_type_domain_matched_files");
        assertThat(Completeness.BASIS_LABEL)
                .isEqualTo("artifact_contributing_files_over_type_domain_matched_files");
    }

    @Test
    void theBasisLabelIsPublishedOnUnknownGroupsToo() {
        // A reader must always know which basis the ABSENT value would have used.
        assertThat(Completeness.unknown(false).basisLabel())
                .isEqualTo("artifact_contributing_files_over_type_domain_matched_files");
        assertThat(Completeness.of(0, 0, false).basisLabel())
                .isEqualTo("artifact_contributing_files_over_type_domain_matched_files");
    }

    @Test
    void theUpperClampNeverAssertsCompletenessRoundingDoesNotSupport() {
        // R12's witness: 26,499 / 26,500 rounds to 1.0000 at four digits on the spec's own largest
        // corpus, which would publish "complete" for an index missing a file.
        Completeness completeness = Completeness.of(26_499, 26_500, false);

        assertThat(completeness.value()).isNotEqualTo("1.0000");
        assertThat(completeness.value()).isEqualTo("0.9999");
    }

    @Test
    void theLowerClampNeverAssertsEmptinessTheCountsDoNotSupport() {
        // The mirror clamp: one indexed file in a large corpus is not zero coverage.
        Completeness completeness = Completeness.of(1, 26_500, false);

        assertThat(completeness.value()).isNotEqualTo("0.0000");
        assertThat(completeness.value()).isEqualTo("0.0001");
    }

    @Test
    void oneMeansExactlyNumeratorEqualsDenominator() {
        assertThat(Completeness.of(262, 262, false).value()).isEqualTo("1.0000");
        assertThat(Completeness.of(1, 1, false).value()).isEqualTo("1.0000");
    }

    @Test
    void zeroMeansExactlyNumeratorZero() {
        // The measured Liferay shape itself: 0 of 262.
        assertThat(Completeness.of(0, 262, false).value()).isEqualTo("0.0000");
    }

    @Test
    void aZeroDenominatorIsUnknownWithBothScalarsStillPublished() {
        // FR-034 / SC-009: reporting 0%, 100%, "complete", or omitting the pair are each falsifying
        // outcomes. UNKNOWN is a literal token, and the two scalars are still published as 0.
        Completeness completeness = Completeness.of(0, 0, false);

        assertThat(completeness.value()).isEqualTo("UNKNOWN");
        assertThat(completeness.numerator()).isZero();
        assertThat(completeness.denominator()).isZero();
    }

    @Test
    void theUnknownFactoryPublishesTheSameShape() {
        // The no-census / legacy-marker-absent / in-flight carrier (FR-021, FR-023).
        Completeness completeness = Completeness.unknown(false);

        assertThat(completeness.value()).isEqualTo("UNKNOWN");
        assertThat(completeness.numerator()).isZero();
        assertThat(completeness.denominator()).isZero();
        assertThat(completeness.partialWalk()).isFalse();
    }

    @Test
    void thePartialWalkFlagRidesTheGroup() {
        // FR-008: a truncated inventory must be distinguishable from a small project.
        assertThat(Completeness.of(12, 262, true).partialWalk()).isTrue();
        assertThat(Completeness.unknown(true).partialWalk()).isTrue();
    }

    @Test
    @DefaultLocale("de-DE")
    void theValueIsLocaleIndependent() {
        // R12 forbids String.format("%.4f", …): under a comma-decimal default locale it emits
        // "0,0458", so two processes on ONE machine could render the same generation differently and
        // still pass their own tests. BigDecimal.toPlainString() is locale-free.
        assertThat(Completeness.of(12, 262, false).value()).isEqualTo("0.0458");
        assertThat(Completeness.of(26_499, 26_500, false).value()).isEqualTo("0.9999");
        assertThat(Completeness.of(262, 262, false).value()).isEqualTo("1.0000");
    }

    @Test
    void halfUpIsTheRoundingMode() {
        // 5 / 80000 = 0.0000625 → HALF_UP at four digits is 0.0001; HALF_DOWN/FLOOR would give 0.0000
        // and then the lower clamp would mask the difference, so the discriminating case is one that
        // rounds UP across a digit boundary without the clamp being involved.
        assertThat(Completeness.of(3, 8, false).value()).isEqualTo("0.3750");
        assertThat(Completeness.of(1, 16_000, false).value()).isEqualTo("0.0001");
        assertThat(Completeness.of(5, 8, false).value()).isEqualTo("0.6250");
    }

    @Test
    void theRatioNeverEscapesTheGroup() {
        // FR-006 / SC-004: a value never appears without its numerator, denominator and basis label.
        // Structurally discharged — the record has no constructor that yields a bare value.
        Completeness completeness = Completeness.of(12, 262, false);

        assertThat(completeness.numerator()).isPositive();
        assertThat(completeness.denominator()).isPositive();
        assertThat(completeness.basisLabel()).isNotBlank();
    }

    @Test
    void anImpossibleRatioIsRefusedAtConstruction() {
        // R4: the numerator is INTERSECTED with the denominator set precisely because fileOf(artifact)
        // can name library-resolved paths the walk never saw. numerator > denominator therefore means
        // the intersection was dropped, and a completeness group must never publish it.
        assertThatThrownBy(() -> Completeness.of(263, 262, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Completeness.of(-1, 262, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Completeness.of(0, -1, false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
