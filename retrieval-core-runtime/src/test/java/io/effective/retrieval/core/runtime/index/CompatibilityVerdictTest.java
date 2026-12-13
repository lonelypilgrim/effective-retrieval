package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.CompatibilityVerdict.Category;
import org.junit.jupiter.api.Test;

/**
 * Feature 174 (T010): the {@link CompatibilityVerdict#evaluate} truth table — one assertion per Category
 * row with the EXACT category, plus the producerBuild-only-delta → COMPATIBLE case and the numeric
 * NEWER_BUILD vs string VERSION_MISMATCH ordering.
 */
class CompatibilityVerdictTest {

    private static final CompatibilityFingerprint CURRENT = new CompatibilityFingerprint("1", "10.4", "build-cur");

    @Test
    void nullStoredFingerprintIsMissingMetadata() {
        assertThat(CompatibilityVerdict.evaluate(CURRENT, null)).isEqualTo(Category.MISSING_METADATA);
    }

    @Test
    void bothVersionDimensionsEqualIsCompatible() {
        CompatibilityFingerprint stored = new CompatibilityFingerprint("1", "10.4", "build-cur");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.COMPATIBLE);
    }

    @Test
    void producerBuildOnlyDeltaIsCompatible() {
        // Both version dimensions equal but producerBuild differs → COMPATIBLE (producerBuild is never a
        // verdict input; prevents false INCOMPATIBLE / SC-005 drift).
        CompatibilityFingerprint stored = new CompatibilityFingerprint("1", "10.4", "a-totally-different-build");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.COMPATIBLE);
    }

    @Test
    void olderLuceneMajorMinorIsVersionMismatch() {
        CompatibilityFingerprint stored = new CompatibilityFingerprint("1", "10.1", "build-old");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.VERSION_MISMATCH);
    }

    @Test
    void olderEngineSchemaIsVersionMismatch() {
        CompatibilityFingerprint stored = new CompatibilityFingerprint("0", "10.4", "build-old");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.VERSION_MISMATCH);
    }

    @Test
    void strictlyGreaterEngineSchemaIsNewerBuild() {
        CompatibilityFingerprint stored = new CompatibilityFingerprint("2", "10.4", "build-future");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.NEWER_BUILD);
    }

    @Test
    void newerLuceneButSameEngineSchemaIsVersionMismatchNotNewerBuild() {
        // NEWER_BUILD keys ONLY on a strictly-greater engine schema; a newer Lucene with equal engine schema
        // is a plain VERSION_MISMATCH (the Lucene dimension carries no ordinal "newer-build" semantics).
        CompatibilityFingerprint stored = new CompatibilityFingerprint("1", "10.9", "build-x");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.VERSION_MISMATCH);
    }

    @Test
    void nonNumericEngineSchemaDifferenceFallsBackToVersionMismatch() {
        // When the stored engine version is non-numeric it cannot be ordered → VERSION_MISMATCH (not
        // NEWER_BUILD), even though string-wise "z" > "1".
        CompatibilityFingerprint stored = new CompatibilityFingerprint("z", "10.4", "build-x");
        assertThat(CompatibilityVerdict.evaluate(CURRENT, stored)).isEqualTo(Category.VERSION_MISMATCH);
    }
}
