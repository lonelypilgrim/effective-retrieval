package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 364 (FR-008) — the appendix-window discriminator in the cursor fingerprint.
 *
 * <p>The failure this guards is silent by construction: replaying an offset minted under one window
 * against a page cut by the other advances by a different stride, so the client re-reads some rows
 * and never sees others while the offset stays arithmetically valid. No diagnostic fires on its own;
 * only a diverging fingerprint produces one. Feature 310 shipped exactly this hole in its sibling
 * seam — the no-effect predicate existed and the codec never read the field — past a green build, and
 * only the final review caught it.
 */
class SearchCursorCodecAppendixWindowTest {

    private static final String NO_FILTER = null;

    @Test
    @DisplayName("the two windows mint DIFFERENT fingerprints when the window is effective")
    void effectiveWindowsMintDifferentFingerprints() {
        String reserved = fingerprint("reserved");
        String additive = fingerprint("additive");

        assertThat(additive).isNotEqualTo(reserved);
    }

    @Test
    @DisplayName("an unset window mints the PRE-FEATURE fingerprint, byte for byte")
    void anUnsetWindowMintsThePreFeatureFingerprint() {
        // The no-effect rule: a request whose window changed nothing passes null here, and the payload
        // must then be indistinguishable from a build that had never heard of this control. Without
        // this, every no-effect request would mint a new cursor and FR-009 would be unsatisfiable.
        assertThat(fingerprint(null)).isEqualTo(fingerprint(""));
        assertThat(fingerprint(null)).isNotEqualTo(fingerprint("reserved"));
    }

    @Test
    @DisplayName("a blank window is treated as unset, not as a window named ' '")
    void aBlankWindowIsTreatedAsUnset() {
        assertThat(fingerprint("   ")).isEqualTo(fingerprint(null));
    }

    @Test
    @DisplayName("the window discriminator is independent of the placement and tie-break ones")
    void theWindowDiscriminatorIsIndependentOfItsSiblings() {
        // Orthogonality, asserted rather than assumed: a fingerprint that collapsed the three controls
        // into one token would make two genuinely different orderings share a cursor.
        RetrievalControls base = controls().withAppendixPlacement("trailing");

        String withoutWindow = SearchCursorCodec.fingerprint("q", NO_FILTER, NO_FILTER, base);
        String withWindow = SearchCursorCodec.fingerprint("q", NO_FILTER, NO_FILTER,
                base.withAppendixWindow("additive"));
        String windowOnly = SearchCursorCodec.fingerprint("q", NO_FILTER, NO_FILTER,
                controls().withAppendixWindow("additive"));

        assertThat(withWindow).isNotEqualTo(withoutWindow).isNotEqualTo(windowOnly);
    }

    @Test
    @DisplayName("the fingerprint is deterministic for one control set")
    void theFingerprintIsDeterministic() {
        assertThat(fingerprint("additive")).isEqualTo(fingerprint("additive"));
    }

    private static String fingerprint(String window) {
        return SearchCursorCodec.fingerprint("q", NO_FILTER, NO_FILTER,
                controls().withAppendixWindow(window));
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
