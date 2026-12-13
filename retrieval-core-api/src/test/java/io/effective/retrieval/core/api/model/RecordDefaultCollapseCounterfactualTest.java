package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 401, US1 (FR-001, FR-003) — what a record-default collapse would actually move.
 *
 * <p>ROADMAP #314 asks whether {@link RetrievalControls#defaults()} should follow the served value
 * for {@code graphExpand}, and refuses "collapsing the layers without measuring what changes for a
 * non-MCP caller". The decision is <b>do not collapse</b>, and this is the executed half of the
 * reason: not an argument that a caller would be affected, but a caller that demonstrably is.
 *
 * <p>{@code SearchCursorCodec.fingerprint} falls back to {@code defaults()} when {@code controls} is
 * {@code null}, and appends a {@code graphExpand} discriminator <b>only when the value is true</b>.
 * That asymmetry is feature 280's FR-015/D9 backward-compatibility rule: the default posture must
 * serialize byte-identically to the pre-feature stream, so only the ON posture diverges. Flipping the
 * record default would therefore change the bytes of every cursor minted with null controls, and
 * would invert which posture is the free one — on a code path with no MCP schema anywhere near it.
 *
 * <p>This test fails if the two ever stop differing, which would mean that compatibility rule had
 * been removed. It is the counterfactual, standing.
 *
 * <p>One cell below records a prediction this feature made and the run refuted: {@code subjectSeed}
 * was expected NOT to be a fingerprint input, and it is one, under the identical rule.
 */
class RecordDefaultCollapseCounterfactualTest {

    private static final String QUERY = "OrderService";

    @Test
    @DisplayName("FR-003 — a null-controls cursor changes bytes if the record default flips")
    void theNullControlsFingerprintWouldChangeIfTheRecordDefaultFlipped() {
        String today = SearchCursorCodec.fingerprint(QUERY, null, null, null);
        String ifCollapsed = SearchCursorCodec.fingerprint(
                QUERY, null, null, RetrievalControls.defaults().withGraphExpand(true));

        assertThat(today)
                .as("the record posture and the served posture must produce DIFFERENT cursor "
                        + "fingerprints; if they stop differing, feature 280's discriminator rule "
                        + "has been removed and this feature's stated cost of collapsing is void")
                .isNotEqualTo(ifCollapsed);
    }

    @Test
    @DisplayName("the null fallback really is the record posture, not merely some other value")
    void theNullFallbackIsTheRecordPosture() {
        // Without this, the cell above is satisfied by null resolving to anything at all, and the
        // claim "a defaults() caller is affected" would not follow from it.
        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, null))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, RetrievalControls.defaults()));
    }

    @Test
    @DisplayName("the OFF posture is the byte-identical one — the asymmetry, asserted")
    void onlyTheOnPostureAppendsADiscriminator() {
        String off = SearchCursorCodec.fingerprint(QUERY, null, null,
                RetrievalControls.defaults().withGraphExpand(false));
        String on = SearchCursorCodec.fingerprint(QUERY, null, null,
                RetrievalControls.defaults().withGraphExpand(true));

        assertThat(off).isEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, null));
        assertThat(on).isNotEqualTo(off);
    }

    @Test
    @DisplayName("subjectSeed carries the SAME cursor cost — this feature predicted otherwise and was wrong")
    void subjectSeedIsAlsoACursorInput() {
        // The first version of this cell asserted that subjectSeed is NOT a fingerprint input, on the
        // reasoning that graphExpand is result-set-defining while subjectSeed only changes which
        // seeds are used. The run refuted it: SearchCursorCodec:107-115 folds subjectSeed in under
        // the identical backward-compat rule (feature 299 FR-002/D4), discriminator appended only
        // when true.
        //
        // So the cost of collapsing is not specific to graphExpand — BOTH splits would move cursor
        // bytes for a null-controls caller, and the compatibility argument against collapsing is
        // stronger than this feature first stated, not weaker.
        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null,
                RetrievalControls.defaults().withSubjectSeed(true)))
                .as("subjectSeed folds into the fingerprint under the same rule as graphExpand")
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, null));
    }
}
