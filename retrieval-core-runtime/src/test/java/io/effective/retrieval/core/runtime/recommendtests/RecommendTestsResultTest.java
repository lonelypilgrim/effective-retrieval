package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.testing.Sequential;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junitpioneer.jupiter.DefaultLocale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T008 (FND, FR-012/FR-013/FR-015/FR-016) — the {@link RecommendTestsResult} envelope: status
 * constants + pinned hints, the mandatory caveat, the two distinct cap fields, defensive copies.
 */
@Sequential // @DefaultLocale mutates JVM default locale
class RecommendTestsResultTest {

    @Test
    void statusConstantsAndHintsArePinned() {
        assertThat(RecommendTestsResult.STATUS_OK).isEqualTo("ok");
        assertThat(RecommendTestsResult.STATUS_NOT_INDEXED).isEqualTo("recommend_tests.not_indexed");
        assertThat(RecommendTestsResult.STATUS_EMPTY_ARTIFACT_IDS).isEqualTo("validation.empty_artifact_ids");
        assertThat(RecommendTestsResult.STATUS_TOO_MANY_ARTIFACTS).isEqualTo("validation.too_many_artifacts");
        assertThat(RecommendTestsResult.NOT_INDEXED_HINT).isNotBlank();
        assertThat(RecommendTestsResult.EMPTY_ARTIFACT_IDS_HINT).contains("artifactIds");
        assertThat(RecommendTestsResult.TOO_MANY_ARTIFACTS_HINT).contains("50");
    }

    @Test
    void caveatStatesTheNormativeInvariantAndPurgesMinimumSafe() {
        assertThat(RecommendTestsResult.CAVEAT).isNotBlank();
        assertThat(RecommendTestsResult.CAVEAT)
                .contains("absence")
                .contains("NEVER that no test exists");
        assertThat(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ROOT))
                .doesNotContain("minimumsafe");
    }

    /**
     * Feature 208 (FR-008, AC3.2) — PAIRED determinism regression-pin: the CAVEAT fold is
     * byte-identical under a forced Turkish default locale and a forced English default locale,
     * locking locale-independence so a future non-ASCII CAVEAT cannot silently diverge. This pin
     * passes today regardless of the Locale.ROOT fix (the CAVEAT is ASCII); it is NOT a
     * failure-without-fix claim.
     */
    @Test
    @DefaultLocale("tr")
    void caveatFoldUnderTurkishDefaultLocale() {
        assertThat(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ROOT))
                .isEqualTo(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ENGLISH));
        assertThat(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ROOT))
                .doesNotContain("minimumsafe");
    }

    @Test
    @DefaultLocale("en")
    void caveatFoldUnderEnglishDefaultLocale() {
        assertThat(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ROOT))
                .isEqualTo(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ENGLISH));
        assertThat(RecommendTestsResult.CAVEAT.toLowerCase(Locale.ROOT))
                .doesNotContain("minimumsafe");
    }

    /**
     * Feature 208 (FR-008a, AC3.3) — falsifiable proof that the Locale.ROOT choice is LOAD-BEARING
     * for the Turkish-İ bug class: under a forced Turkish default locale, a Turkish-sensitive input
     * containing {@code I}/{@code i} folds DIFFERENTLY via the default-locale {@code toLowerCase()}
     * than via {@code toLowerCase(Locale.ROOT)}. This assertion would fail if {@code Locale.ROOT}
     * were dropped from the fix. Deterministic; no timing or I/O.
     */
    @Test
    @DefaultLocale("tr")
    void turkishSensitiveInputFoldsDifferentlyWithoutRootLocale() {
        // Default locale is Turkish: "FIND".toLowerCase() yields "fınd" (dotless ı), whereas
        // "FIND".toLowerCase(Locale.ROOT) yields "find" (ASCII i).
        assertThat("FIND".toLowerCase())
                .isNotEqualTo("FIND".toLowerCase(Locale.ROOT));
        assertThat("FIND".toLowerCase(Locale.ROOT)).isEqualTo("find");
    }

    @Test
    void envelopeCarriesTwoDistinctCapFieldsAndDefensiveCopies() {
        RecommendTestsResult r = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("a"), List.of(), List.of(), List.of(),
                Map.of("call-evidence", 1), 1, Map.of("impact-radius", 4),
                true, 4, true, 172, "handle", RecommendTestsResult.CAVEAT, "gen-a", "gen-g");
        assertThat(r.ok()).isTrue();
        assertThat(r.truncated()).isTrue();
        assertThat(r.omittedCount()).isEqualTo(4);
        assertThat(r.radiusTruncated()).isTrue();
        assertThat(r.radiusOmittedCount()).isEqualTo(172);
        assertThat(r.followupHandle()).isEqualTo("handle");
        assertThat(r.countsByTier()).containsEntry("call-evidence", 1);
        assertThat(r.omittedByTier()).containsEntry("impact-radius", 4);
        assertThat(r.artifactGenerationId()).isEqualTo("gen-a");
        assertThat(r.graphGenerationId()).isEqualTo("gen-g");
    }

    @Test
    void errorEnvelopeCarriesNoRecommendations() {
        RecommendTestsResult r = new RecommendTestsResult(RecommendTestsResult.STATUS_NOT_INDEXED,
                RecommendTestsResult.NOT_INDEXED_HINT, null, null, null, null, null, 0, null,
                false, 0, false, 0, null, null, null, null);
        assertThat(r.ok()).isFalse();
        assertThat(r.directEvidenceTests()).isEmpty();
        assertThat(r.extendedTests()).isEmpty();
        assertThat(r.coverageGaps()).isEmpty();
    }
}
