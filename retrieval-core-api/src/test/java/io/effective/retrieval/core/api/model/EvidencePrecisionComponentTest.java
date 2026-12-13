package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-001, FR-002, FR-003) — the {@code precision} component's contract on the served
 * {@link Evidence} record.
 *
 * <p>The load-bearing cells here are the two that assert what the compact constructor does
 * <em>not</em> do. A cross-check between {@code precision} and the line fields would be the
 * derivation FR-003 forbids, and it would be invisible to any test that only constructs
 * self-consistent evidence: the whole point of this feature is that a fabricated {@code (1, 1)}
 * placeholder and a genuine one-line span carry identical integers and opposite meanings.
 */
class EvidencePrecisionComponentTest {

    private static final String PRODUCER = "test-producer";
    private static final String PATH = "src/main/java/Example.java";
    private static final String REASON = "unit fixture";

    @Test
    @DisplayName("the eight-component constructor carries the declared member through unchanged")
    void eightArgConstructorCarriesTheMember() {
        for (EvidencePrecision member : EvidencePrecision.values()) {
            Evidence evidence = new Evidence(
                    PRODUCER, PATH, 10, 20, "snippet", REASON, Confidence.EXACT, member);

            assertThat(evidence.precision())
                    .as("member %s must survive construction", member)
                    .isEqualTo(member);
        }
    }

    @Test
    @DisplayName("the seven-component overload leaves precision unstated, not defaulted")
    void sevenArgOverloadLeavesPrecisionUnstated() {
        Evidence evidence = new Evidence(
                PRODUCER, PATH, 10, 20, "snippet", REASON, Confidence.EXACT);

        assertThat(evidence.precision())
                .as("an unwired site states nothing; null is 'not stated', never a member")
                .isNull();
    }

    @Test
    @DisplayName("the overload preserves every other component exactly")
    void sevenArgOverloadPreservesEveryOtherComponent() {
        Evidence viaOverload = new Evidence(
                PRODUCER, PATH, 10, 20, "snippet", REASON, Confidence.INFERRED);
        Evidence viaCanonical = new Evidence(
                PRODUCER, PATH, 10, 20, "snippet", REASON, Confidence.INFERRED, null);

        assertThat(viaOverload).isEqualTo(viaCanonical);
    }

    @Test
    @DisplayName("FILE_LEVEL survives a fabricated (1, 1) placeholder — no cross-check with the lines")
    void fileLevelSurvivesAFabricatedOneOnePlaceholder() {
        Evidence fabricated = new Evidence(
                PRODUCER, PATH, 1, 1, null, "whole-file placeholder", Confidence.EXACT,
                EvidencePrecision.FILE_LEVEL);

        assertThat(fabricated.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(fabricated.lineStart()).isEqualTo(1);
        assertThat(fabricated.lineEnd()).isEqualTo(1);
    }

    @Test
    @DisplayName("EXACT_RANGE survives the identical (1, 1) integers — the discriminating pair")
    void exactRangeSurvivesTheIdenticalOneOneIntegers() {
        Evidence genuine = new Evidence(
                PRODUCER, PATH, 1, 1, null, "one-line parser span", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE);

        assertThat(genuine.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(genuine.lineStart()).isEqualTo(1);
        assertThat(genuine.lineEnd()).isEqualTo(1);
    }

    @Test
    @DisplayName("EXACT_RANGE survives both lines null, and FILE_LEVEL survives a full range")
    void noCombinationOfPrecisionAndLinesIsRejected() {
        assertThat(new Evidence(PRODUCER, PATH, null, null, null, REASON, Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE).precision())
                .as("a nonsensical pairing is a producer bug, not a constructor concern; "
                        + "rejecting it here would be the derivation FR-003 forbids")
                .isEqualTo(EvidencePrecision.EXACT_RANGE);

        assertThat(new Evidence(PRODUCER, PATH, 10, 400, null, REASON, Confidence.EXACT,
                EvidencePrecision.FILE_LEVEL).precision())
                .isEqualTo(EvidencePrecision.FILE_LEVEL);
    }

    @Test
    @DisplayName("the pre-existing line-order check still throws, on both constructors")
    void lineOrderValidationIsUnchanged() {
        assertThatThrownBy(() -> new Evidence(
                PRODUCER, PATH, 20, 10, null, REASON, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lineEnd must be >= lineStart");

        assertThatThrownBy(() -> new Evidence(
                PRODUCER, PATH, 20, 10, null, REASON, Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lineEnd must be >= lineStart");
    }

    @Test
    @DisplayName("the pre-existing required-field checks still throw, on the eight-arg constructor")
    void requiredFieldValidationIsUnchanged() {
        assertThatThrownBy(() -> new Evidence(
                " ", PATH, 1, 1, null, REASON, Confidence.EXACT, EvidencePrecision.FILE_LEVEL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("producer");

        assertThatThrownBy(() -> new Evidence(
                PRODUCER, PATH, 1, 1, null, " ", Confidence.EXACT, EvidencePrecision.FILE_LEVEL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason");

        assertThatThrownBy(() -> new Evidence(
                PRODUCER, PATH, 1, 1, null, REASON, null, EvidencePrecision.FILE_LEVEL))
                .isInstanceOf(NullPointerException.class);
    }
}
