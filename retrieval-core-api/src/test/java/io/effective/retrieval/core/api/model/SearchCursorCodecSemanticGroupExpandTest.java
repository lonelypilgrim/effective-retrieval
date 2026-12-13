package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 (FR-015 / SC-007): {@code semanticGroupExpand} folds into the cursor fingerprint under
 * the same backward-compat rule every discriminator before it follows — absent ≡ false ≡ pre-feature,
 * and only {@code true} diverges.
 *
 * <p><b>Why the fingerprint and not the envelope.</b> There is no {@code appliedControls} echo block
 * anywhere in a served response, so a new control does not reach the wire by being a field. It reaches
 * it through this SHA-256, which is embedded in {@code pageInfo.cursor} and {@code continuation.cursor}.
 * That makes this the single place feature 371 could have broken byte-identity, which is why it has a
 * test of its own rather than relying on the envelope goldens alone.
 *
 * <p><b>Both directions are asserted.</b> A guard that only proved "off is unchanged" would pass just
 * as well if the discriminator were never appended at all — and a fingerprint that ignores a
 * result-set-defining control silently serves page 2 from a different ordered list than page 1, which
 * is strictly worse than a mismatch error.
 */
class SearchCursorCodecSemanticGroupExpandTest {

    private static final String QUERY = "order service";
    private static final String KIND = "java.class";
    private static final String MODULE = "orders";

    @Test
    @DisplayName("absent equals explicit false, and both equal the pre-feature fingerprint")
    void absentEqualsExplicitFalse() {
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls explicitFalse = off.withSemanticGroupExpand(false);

        String fpAbsent = SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, off);
        String fpExplicitFalse = SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, explicitFalse);

        assertThat(fpAbsent).isEqualTo(fpExplicitFalse);
    }

    @Test
    @DisplayName("true produces a DISTINCT fingerprint — without this the guard is decoration")
    void trueProducesDistinctFingerprint() {
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls on = off.withSemanticGroupExpand(true);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, on))
                .as("a result-set-defining control that does not move the fingerprint lets page 2 be "
                        + "served from a different ordered list than page 1, and nothing fails")
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, off));
    }

    @Test
    @DisplayName("the discriminator composes with the others rather than replacing them")
    void composesWithOtherDiscriminators() {
        RetrievalControls base = RetrievalControls.defaults();

        String graphOnly = SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, base.withGraphExpand(true));
        String semanticOnly = SearchCursorCodec.fingerprint(QUERY, KIND, MODULE,
                base.withSemanticGroupExpand(true));
        String both = SearchCursorCodec.fingerprint(QUERY, KIND, MODULE,
                base.withGraphExpand(true).withSemanticGroupExpand(true));

        assertThat(both).isNotEqualTo(graphOnly);
        assertThat(both).isNotEqualTo(semanticOnly);
        assertThat(graphOnly).isNotEqualTo(semanticOnly);
    }

    @Test
    @DisplayName("a round-tripped cursor preserves the control's contribution")
    void encodedCursorCarriesTheDiscriminator() {
        RetrievalControls on = RetrievalControls.defaults().withSemanticGroupExpand(true);
        RetrievalControls off = RetrievalControls.defaults();

        String cursorOn = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                "generation-1", SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, on), 20));
        String cursorOff = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                "generation-1", SearchCursorCodec.fingerprint(QUERY, KIND, MODULE, off), 20));

        assertThat(cursorOn)
                .as("the served cursor is where the fingerprint actually reaches a client")
                .isNotEqualTo(cursorOff);
    }
}
