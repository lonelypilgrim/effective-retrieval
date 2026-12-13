package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.CompatibilityVerdict.Category;
import org.junit.jupiter.api.Test;

/**
 * Feature 174 (T011): determinism / idempotency of {@link CompatibilityVerdict#evaluate} and the
 * half-fingerprint normalization basis (a partial stored fingerprint never reads COMPATIBLE).
 */
class CompatibilityVerdictDeterminismTest {

    private static final CompatibilityFingerprint CURRENT = new CompatibilityFingerprint("1", "10.4", "build-cur");

    @Test
    void evaluateIsIdempotentAcrossRepeatedCalls() {
        CompatibilityFingerprint stored = new CompatibilityFingerprint("1", "10.1", "p");
        Category first = CompatibilityVerdict.evaluate(CURRENT, stored);
        Category second = CompatibilityVerdict.evaluate(CURRENT, stored);
        Category third = CompatibilityVerdict.evaluate(CURRENT, stored);
        assertThat(first).isEqualTo(Category.VERSION_MISMATCH);
        assertThat(second).isEqualTo(first);
        assertThat(third).isEqualTo(first);
    }

    @Test
    void partialFingerprintNormalizesToMissingMetadataNeverCompatible() {
        // A manifest carrying only one of the three fields assembles to null via fromManifestFields, so the
        // verdict reads MISSING_METADATA — never a half-fingerprint COMPATIBLE.
        CompatibilityFingerprint partial =
                CompatibilityFingerprint.fromManifestFields("1", null, "build-cur");
        assertThat(partial).isNull();
        assertThat(CompatibilityVerdict.evaluate(CURRENT, partial)).isEqualTo(Category.MISSING_METADATA);
    }

    @Test
    void blankFieldHandlingNormalizesToMissingMetadata() {
        CompatibilityFingerprint blanks =
                CompatibilityFingerprint.fromManifestFields("  ", "  ", "  ");
        assertThat(blanks).isNull();
        assertThat(CompatibilityVerdict.evaluate(CURRENT, blanks)).isEqualTo(Category.MISSING_METADATA);
    }
}
