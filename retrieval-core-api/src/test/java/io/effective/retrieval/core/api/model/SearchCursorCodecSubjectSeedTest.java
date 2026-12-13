package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 299 (T009 / TQ-009): the {@code subjectSeed} discriminator folds into the cursor fingerprint
 * with the same backward-compat rule as graphExpand — the codec appends it ONLY when the (effective)
 * control has {@code subjectSeed==true}. The caller feeds the codec a POST-RESOLUTION effective control,
 * so the no-effect case (control on but nothing seeded) is represented as {@code withSubjectSeed(false)}
 * and MUST reproduce the control-off cursor byte-for-byte.
 */
class SearchCursorCodecSubjectSeedTest {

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
        if (controls.implExpand()) {
            payload = payload + SEPARATOR + "implExpand";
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
        RetrievalControls off = RetrievalControls.defaults().withGraphExpand(true);
        RetrievalControls explicitFalse = off.withSubjectSeed(false);

        String fpAbsent = SearchCursorCodec.fingerprint("HibernatePatientDAO tests", "test.junit.method",
                null, off);
        String fpExplicitFalse = SearchCursorCodec.fingerprint("HibernatePatientDAO tests",
                "test.junit.method", null, explicitFalse);
        String preFeature = preFeatureFingerprint("HibernatePatientDAO tests", "test.junit.method", null, off);

        assertThat(fpAbsent).isEqualTo(fpExplicitFalse);
        assertThat(fpAbsent).isEqualTo(preFeature);
    }

    @Test
    void effectiveControlThatSeededDivergesTheFingerprint() {
        RetrievalControls seededEffective = RetrievalControls.defaults().withGraphExpand(true)
                .withSubjectSeed(true);
        RetrievalControls off = RetrievalControls.defaults().withGraphExpand(true);

        String fpSeeded = SearchCursorCodec.fingerprint("HibernatePatientDAO tests", "test.junit.method",
                null, seededEffective);
        String fpOff = SearchCursorCodec.fingerprint("HibernatePatientDAO tests", "test.junit.method",
                null, off);

        assertThat(fpSeeded).isNotEqualTo(fpOff);
        assertThat(fpSeeded).isNotEqualTo(preFeatureFingerprint("HibernatePatientDAO tests",
                "test.junit.method", null, off));
    }

    @Test
    void noEffectEffectiveControlIsByteIdenticalToControlOff() {
        // When the control was on but nothing seeded (no distinctive subject OR expansion off), the caller
        // hands the codec withSubjectSeed(false); the cursor MUST equal the control-off cursor (FR-002a).
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls noEffect = off.withSubjectSeed(false);

        assertThat(SearchCursorCodec.fingerprint("service manager tests", null, null, noEffect))
                .isEqualTo(SearchCursorCodec.fingerprint("service manager tests", null, null, off));
    }

    @Test
    void subjectSeedIsOrthogonalToGraphAndImplExpand() {
        RetrievalControls base = RetrievalControls.defaults();
        String fpNeither = SearchCursorCodec.fingerprint("q", null, null, base);
        String fpSubjectOnly = SearchCursorCodec.fingerprint("q", null, null, base.withSubjectSeed(true));
        String fpGraphOnly = SearchCursorCodec.fingerprint("q", null, null, base.withGraphExpand(true));
        String fpBoth = SearchCursorCodec.fingerprint("q", null, null,
                base.withGraphExpand(true).withSubjectSeed(true));

        assertThat(Set.of(fpNeither, fpSubjectOnly, fpGraphOnly, fpBoth)).hasSize(4);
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
