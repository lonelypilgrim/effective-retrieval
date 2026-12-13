package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 293 (FR-015): the {@code implExpand} control folds into the cursor fingerprint with the same
 * backward-compat rule as graphExpand — absent ≡ false ≡ pre-feature; only true diverges.
 */
class SearchCursorCodecImplExpandTest {

    private static final String SEPARATOR = "\t";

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
        if (controls.graphExpand()) {
            payload = payload + SEPARATOR + "graphExpand";
        }
        if (controls.minConfidence() != null) {
            payload = payload + SEPARATOR + "minConfidence=" + controls.minConfidence().name();
        }
        if (!controls.phaseFilter().isEmpty()) {
            payload = payload + SEPARATOR + "phaseFilter=" + sortedPhaseNames(controls.phaseFilter());
        }
        return sha256Hex(payload);
    }

    @Test
    void absentEqualsExplicitFalseEqualsPreFeatureFingerprint() {
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls explicitFalse = off.withImplExpand(false);

        String fpAbsent = SearchCursorCodec.fingerprint("order service", "java.class", "orders", off);
        String fpExplicitFalse = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                explicitFalse);
        String preFeature = preFeatureFingerprint("order service", "java.class", "orders", off);

        assertThat(fpAbsent).isEqualTo(fpExplicitFalse);
        assertThat(fpAbsent).isEqualTo(preFeature);
    }

    @Test
    void implExpandTrueProducesDistinctFingerprint() {
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls on = off.withImplExpand(true);

        String fpOff = SearchCursorCodec.fingerprint("q", null, null, off);
        String fpOn = SearchCursorCodec.fingerprint("q", null, null, on);

        assertThat(fpOn).isNotEqualTo(fpOff);
        assertThat(fpOn).isNotEqualTo(preFeatureFingerprint("q", null, null, off));
    }

    @Test
    void graphExpandTrueImplExpandOmittedMatchesPreFeatureGraphExpandCursor() {
        RetrievalControls graphOnly = RetrievalControls.defaults().withGraphExpand(true);
        String fp = SearchCursorCodec.fingerprint("q", null, null, graphOnly);
        String preFeatureGraph = preFeatureFingerprint("q", null, null, graphOnly);

        assertThat(fp).isEqualTo(preFeatureGraph);
    }

    @Test
    void graphExpandTrueImplExpandTrueIsDistinctFromGraphExpandTrueImplExpandFalse() {
        RetrievalControls graphOnly = RetrievalControls.defaults().withGraphExpand(true);
        RetrievalControls both = graphOnly.withImplExpand(true);

        String fpGraphOnly = SearchCursorCodec.fingerprint("q", null, null, graphOnly);
        String fpBoth = SearchCursorCodec.fingerprint("q", null, null, both);

        assertThat(fpBoth).isNotEqualTo(fpGraphOnly);
    }

    @Test
    void implExpandIsOrthogonalToGraphExpandInFingerprint() {
        RetrievalControls base = RetrievalControls.defaults();
        String fpNeither = SearchCursorCodec.fingerprint("q", null, null, base);
        String fpGraphOnly = SearchCursorCodec.fingerprint("q", null, null, base.withGraphExpand(true));
        String fpImplOnly = SearchCursorCodec.fingerprint("q", null, null, base.withImplExpand(true));
        String fpBoth = SearchCursorCodec.fingerprint("q", null, null,
                base.withGraphExpand(true).withImplExpand(true));

        assertThat(Set.of(fpNeither, fpGraphOnly, fpImplOnly, fpBoth)).hasSize(4);
    }

    private static String sortedPhaseNames(Set<MatchPhase> phases) {
        return phases.stream().map(MatchPhase::name).sorted().reduce((a, b) -> a + "," + b).orElse("");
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
