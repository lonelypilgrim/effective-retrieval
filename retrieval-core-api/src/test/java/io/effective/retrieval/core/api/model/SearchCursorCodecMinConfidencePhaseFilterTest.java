package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 289 (FR-012): the {@code minConfidence}/{@code phaseFilter} cursor-fingerprint fold. Mirrors
 * {@code SearchCursorCodecGraphExpandTest} — a default-filters request is BYTE-IDENTICAL to the
 * pre-289 fingerprint (no legacy cursor changes), and a non-default value trips
 * {@code CURSOR_PARAMETER_MISMATCH} semantics at the fingerprint level (a differing hash).
 */
class SearchCursorCodecMinConfidencePhaseFilterTest {

    @Test
    void defaultFiltersFingerprintIsByteIdenticalToAControlsInstanceThatNeverTouchedTheTwoFields() {
        RetrievalControls untouched = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
        RetrievalControls explicitDefaults = untouched.withMinConfidence(null).withPhaseFilter(Set.of());

        String fpUntouched = SearchCursorCodec.fingerprint("order service", "java.class", "orders", untouched);
        String fpExplicitDefaults =
                SearchCursorCodec.fingerprint("order service", "java.class", "orders", explicitDefaults);

        assertThat(fpUntouched).isEqualTo(fpExplicitDefaults);
    }

    @Test
    void minConfidenceProducesADifferentFingerprintThanTheDefault() {
        RetrievalControls base = RetrievalControls.defaults();
        RetrievalControls floored = base.withMinConfidence(Confidence.INFERRED);

        String fpBase = SearchCursorCodec.fingerprint("q", null, null, base);
        String fpFloored = SearchCursorCodec.fingerprint("q", null, null, floored);

        assertThat(fpFloored).isNotEqualTo(fpBase);
        // Idempotent: same value -> same fingerprint.
        assertThat(fpFloored)
                .isEqualTo(SearchCursorCodec.fingerprint("q", null, null, base.withMinConfidence(Confidence.INFERRED)));
    }

    @Test
    void phaseFilterOrderIndependenceSameSetDifferentOrderFoldsToTheSameFingerprint() {
        RetrievalControls base = RetrievalControls.defaults();
        RetrievalControls bmThenGraph = base.withPhaseFilter(Set.of(MatchPhase.BM25, MatchPhase.GRAPH));
        RetrievalControls graphThenBm = base.withPhaseFilter(Set.of(MatchPhase.GRAPH, MatchPhase.BM25));

        String fp1 = SearchCursorCodec.fingerprint("q", null, null, bmThenGraph);
        String fp2 = SearchCursorCodec.fingerprint("q", null, null, graphThenBm);

        assertThat(fp1).isEqualTo(fp2);
        // ... but differs from the empty (default) phaseFilter.
        assertThat(fp1).isNotEqualTo(SearchCursorCodec.fingerprint("q", null, null, base));
    }

    @Test
    void canonicalSuffixOrderMinConfidenceThenPhaseFilterAfterGraphExpandEachAloneWhenOnlyOneNonDefault() {
        RetrievalControls base = RetrievalControls.defaults().withGraphExpand(true);
        RetrievalControls minOnly = base.withMinConfidence(Confidence.EXACT);
        RetrievalControls phaseOnly = base.withPhaseFilter(Set.of(MatchPhase.BM25));
        RetrievalControls both = base.withMinConfidence(Confidence.EXACT).withPhaseFilter(Set.of(MatchPhase.BM25));

        String fpGraphOnly = SearchCursorCodec.fingerprint("q", null, null, base);
        String fpMinOnly = SearchCursorCodec.fingerprint("q", null, null, minOnly);
        String fpPhaseOnly = SearchCursorCodec.fingerprint("q", null, null, phaseOnly);
        String fpBoth = SearchCursorCodec.fingerprint("q", null, null, both);

        // Reconstruct the exact expected payloads (FR-012 canonical order: graphExpand, then
        // minConfidence, then phaseFilter) using the SAME whitelist components as the codec, and
        // assert the served fingerprint matches the SHA-256 of that exact string — pinning the order.
        String payloadBase = preMinConfidencePhaseFilterPayload("q", null, null, base) + "\tgraphExpand";
        String payloadMinOnly = payloadBase + "\tminConfidence=EXACT";
        String payloadPhaseOnly = payloadBase + "\tphaseFilter=BM25";
        String payloadBoth = payloadBase + "\tminConfidence=EXACT" + "\tphaseFilter=BM25";

        assertThat(fpGraphOnly).isEqualTo(sha256Hex(payloadBase));
        assertThat(fpMinOnly).isEqualTo(sha256Hex(payloadMinOnly));
        assertThat(fpPhaseOnly).isEqualTo(sha256Hex(payloadPhaseOnly));
        assertThat(fpBoth).isEqualTo(sha256Hex(payloadBoth));
    }

    @Test
    void cursorMintedUnderMinConfidenceReplayedUnderNullMismatches() {
        RetrievalControls minted = RetrievalControls.defaults().withMinConfidence(Confidence.INFERRED);
        RetrievalControls replayed = RetrievalControls.defaults();

        String fpMinted = SearchCursorCodec.fingerprint("q", "java.class", "mod", minted);
        String fpReplayed = SearchCursorCodec.fingerprint("q", "java.class", "mod", replayed);

        assertThat(fpMinted).isNotEqualTo(fpReplayed);
    }

    private static String preMinConfidencePhaseFilterPayload(String query, String kindFilter, String moduleFilter,
            RetrievalControls controls) {
        QueryFilters filters = controls.queryFilters() == null ? QueryFilters.empty() : controls.queryFilters();
        return String.join("\t",
                normalize(query),
                normalize(kindFilter),
                normalize(moduleFilter),
                Double.toString(controls.minScore()),
                Integer.toString(controls.bm25MaxCandidates()),
                filters.fingerprintComponent(),
                Boolean.toString(controls.includeFuzzyMatches()));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
