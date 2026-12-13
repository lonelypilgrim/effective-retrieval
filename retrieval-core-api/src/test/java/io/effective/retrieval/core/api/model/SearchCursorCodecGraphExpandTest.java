package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 280 (FR-015 / D9): the {@code graphExpand} control folds into the cursor parameter
 * fingerprint with a strict backward-compat rule — absent ≡ false ≡ the PRE-FEATURE fingerprint
 * (so no legacy cursor changes), and only {@code graphExpand=true} produces a distinct fingerprint.
 */
class SearchCursorCodecGraphExpandTest {

    private static final String SEPARATOR = "\t";

    /**
     * Independent reconstruction of the EXACT pre-feature (Feature-133) fingerprint payload for an
     * omitting request — query/kind/module + minScore + bm25MaxCandidates + QueryFilters + includeFuzzyMatches.
     * This is the byte stream the codec produced BEFORE graphExpand existed; the default-OFF fingerprint
     * MUST hash identically to it.
     */
    private static String preFeatureFingerprint(String query, String kindFilter, String moduleFilter,
            RetrievalControls controls) {
        QueryFilters filters = controls.queryFilters() == null ? QueryFilters.empty() : controls.queryFilters();
        String payload = String.join(SEPARATOR,
                normalize(query),
                normalize(kindFilter),
                normalize(moduleFilter),
                Double.toString(controls.minScore()),
                Integer.toString(controls.bm25MaxCandidates()),
                filters.fingerprintComponent(),
                Boolean.toString(controls.includeFuzzyMatches()));
        return sha256Hex(payload);
    }

    @Test
    void absentEqualsExplicitFalseEqualsPreFeatureFingerprint() {
        RetrievalControls off = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
        RetrievalControls explicitFalse = off.withGraphExpand(false);

        String fpAbsent = SearchCursorCodec.fingerprint("order service", "java.class", "orders", off);
        String fpExplicitFalse = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                explicitFalse);
        String preFeature = preFeatureFingerprint("order service", "java.class", "orders", off);

        // (a) absent ≡ explicit-false
        assertThat(fpAbsent).isEqualTo(fpExplicitFalse);
        // (b) and BOTH are byte-identical to the captured pre-feature fingerprint (no legacy-cursor churn).
        assertThat(fpAbsent).isEqualTo(preFeature);
    }

    @Test
    void graphExpandTrueProducesDistinctFingerprintNoCollision() {
        RetrievalControls off = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
        RetrievalControls on = off.withGraphExpand(true);

        String fpOff = SearchCursorCodec.fingerprint("q", null, null, off);
        String fpOn = SearchCursorCodec.fingerprint("q", null, null, on);

        // (c) graphExpand=true ⇒ a DISTINCT fingerprint, with no collision against the pre-feature payload.
        assertThat(fpOn).isNotEqualTo(fpOff);
        assertThat(fpOn).isNotEqualTo(preFeatureFingerprint("q", null, null, off));
        // Idempotent: same flag ⇒ same fingerprint.
        assertThat(fpOn).isEqualTo(SearchCursorCodec.fingerprint("q", null, null, off.withGraphExpand(true)));
    }

    @Test
    void graphExpandIsOrthogonalToIncludeFuzzyMatches() {
        RetrievalControls base = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
        String fpNeither = SearchCursorCodec.fingerprint("q", null, null, base);
        String fpFuzzyOnly = SearchCursorCodec.fingerprint("q", null, null, base.withIncludeFuzzyMatches(true));
        String fpGraphOnly = SearchCursorCodec.fingerprint("q", null, null, base.withGraphExpand(true));
        String fpBoth = SearchCursorCodec.fingerprint("q", null, null,
                base.withIncludeFuzzyMatches(true).withGraphExpand(true));

        assertThat(Set.of(fpNeither, fpFuzzyOnly, fpGraphOnly, fpBoth)).hasSize(4);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
