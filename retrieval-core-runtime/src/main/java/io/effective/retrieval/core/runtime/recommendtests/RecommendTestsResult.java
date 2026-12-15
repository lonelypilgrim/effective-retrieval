package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import java.util.Map;

/**
 * Feature 152 — the BOUNDED, deterministic, evidence-backed result envelope returned by the
 * {@code recommend_tests} MCP tool and the {@code recommend-tests} CLI command (both via the shared
 * {@link RecommendTestsService}). A pure READ model computed per call by {@link RecommendTestsReadModel} from
 * the active {@code GraphSnapshot}: mints NO facts, runs NO resolver, calls NO LLM, emits NO score.
 *
 * <p><b>Two output partitions</b> (FR-015): {@link #directEvidenceTests()} ({@code call-evidence} +
 * {@code class-naming}) and {@link #extendedTests()} (adds {@code impact-radius}; never repeats a test already
 * in directEvidenceTests). {@link #coverageGaps()} is first-class (70.5% of methods are gaps). The mandatory
 * non-empty {@link #caveat()} states the normative invariant: <i>the absence of a test in any tier means no
 * link was found in the graph, NEVER that no test exists.</i>
 *
 * <p><b>Two independent caps</b> (gate-2 O1): {@link #radiusTruncated()}/{@link #radiusOmittedCount()} report
 * the INPUT radius cap (the type-filtered reverse set trimmed to 50 BEFORE expansion), DISTINCT from the
 * per-tier OUTPUT cap {@link #truncated()}/{@link #omittedCount()}; output byte loss is disclosed separately from radius loss.
 * An existing {@link #followupHandle()} is a diagnostic locator, not a consumed continuation token.
 */
public record RecommendTestsResult(
            String status,
        String recoveryHint,
        List<String> changeSet,
        List<RecommendedTest> directEvidenceTests,
        List<RecommendedTest> extendedTests,
        List<CoverageGap> coverageGaps,
        Map<String, Integer> countsByTier,
        int totalDistinct,
        Map<String, Integer> omittedByTier,
        boolean truncated,
        int omittedCount,
        boolean radiusTruncated,
        int radiusOmittedCount,
        String followupHandle,
        String caveat,
        String artifactGenerationId,
        String graphGenerationId,
        PackingEvidence packingEvidence,
        // Feature 259 lane (caveat) — the recall-lower-bound caveat(s) surfaced additively per subject, so
        // recommend_tests and get_test_coverage emit the IDENTICAL test_coverage.recall_lower_bound for the
        // same target (FR-015). The mandatory string CAVEAT (above) is byte-unchanged.
        List<io.effective.retrieval.core.api.model.Diagnostic> recallDiagnostics,
        Delivery delivery,
        @com.fasterxml.jackson.annotation.JsonIgnore TestReferences testReferences
) {
    public RecommendTestsResult(
            String status, String recoveryHint, List<String> changeSet, List<RecommendedTest> directEvidenceTests,
                List<RecommendedTest> extendedTests, List<CoverageGap> coverageGaps,
                Map<String, Integer> countsByTier, int totalDistinct, Map<String, Integer> omittedByTier,
                boolean truncated, int omittedCount, boolean radiusTruncated, int radiusOmittedCount,
                String followupHandle, String caveat, String artifactGenerationId, String graphGenerationId,
                PackingEvidence packingEvidence,
                List<io.effective.retrieval.core.api.model.Diagnostic> recallDiagnostics, Delivery delivery) {
        this(
                status, recoveryHint, changeSet, directEvidenceTests, extendedTests, coverageGaps, countsByTier,
                totalDistinct, omittedByTier, truncated, omittedCount, radiusTruncated, radiusOmittedCount,
                followupHandle, caveat, artifactGenerationId, graphGenerationId, packingEvidence,
                recallDiagnostics, delivery, null);
    }

    public RecommendTestsResult withTestReferences(TestReferences refs) {
        return new RecommendTestsResult(
                status, recoveryHint, changeSet, directEvidenceTests, extendedTests, coverageGaps, countsByTier,
                totalDistinct, omittedByTier, truncated, omittedCount, radiusTruncated, radiusOmittedCount,
                followupHandle, caveat, artifactGenerationId, graphGenerationId, packingEvidence,
                recallDiagnostics, delivery, refs);
    }

    /** Delivery knowledge is separate from delivered rows and from domain count/radius caps. */
    public record Delivery(String reason, Integer materializedTests, Integer returnedTests,
                           Integer byteOmittedCount, Integer capOmittedCount, Map<String, Integer> knownCountsByTier,
                           Integer coverageGapCount, Integer recallDiagnosticCount, List<String> omittedFields) {
        public Delivery {
            knownCountsByTier = knownCountsByTier == null ? Map.of() : Map.copyOf(knownCountsByTier);
            omittedFields = omittedFields == null ? List.of() : List.copyOf(omittedFields);
        }
    }

    /** Existing nineteen-argument callers have no delivery loss metadata. */
    public RecommendTestsResult(String status, String recoveryHint, List<String> changeSet,
            List<RecommendedTest> directEvidenceTests, List<RecommendedTest> extendedTests,
            List<CoverageGap> coverageGaps, Map<String, Integer> countsByTier, int totalDistinct,
            Map<String, Integer> omittedByTier, boolean truncated, int omittedCount, boolean radiusTruncated,
            int radiusOmittedCount, String followupHandle, String caveat, String artifactGenerationId,
            String graphGenerationId, PackingEvidence packingEvidence,
            List<io.effective.retrieval.core.api.model.Diagnostic> recallDiagnostics) {
        this(status, recoveryHint, changeSet, directEvidenceTests, extendedTests, coverageGaps, countsByTier,
                totalDistinct, omittedByTier, truncated, omittedCount, radiusTruncated, radiusOmittedCount,
                followupHandle, caveat, artifactGenerationId, graphGenerationId, packingEvidence, recallDiagnostics, null);
    }

    /**
     * Back-compatible 17-arg constructor — {@code packingEvidence} (feature 156, OBSERVABILITY-ONLY) defaults
     * to {@code null} and {@code recallDiagnostics} (feature 259) to empty. SAFE defaulting overload (it
     * forwards all prior components verbatim and only defaults the new fields). Present ONLY on truncation.
     */
    public RecommendTestsResult(
            String status, String recoveryHint, List<String> changeSet,
            List<RecommendedTest> directEvidenceTests, List<RecommendedTest> extendedTests,
            List<CoverageGap> coverageGaps, Map<String, Integer> countsByTier, int totalDistinct,
            Map<String, Integer> omittedByTier, boolean truncated, int omittedCount, boolean radiusTruncated,
            int radiusOmittedCount, String followupHandle, String caveat, String artifactGenerationId,
            String graphGenerationId
    ) {
        this(status, recoveryHint, changeSet, directEvidenceTests, extendedTests, coverageGaps, countsByTier,
                totalDistinct, omittedByTier, truncated, omittedCount, radiusTruncated, radiusOmittedCount,
                followupHandle, caveat, artifactGenerationId, graphGenerationId, null, List.of());
    }

    /** Feature 156: a copy with the degenerate-{@code scoreBasis} packing evidence attached (truncation-only). */
    public RecommendTestsResult withPackingEvidence(PackingEvidence packingEvidence) {
        return new RecommendTestsResult(status, recoveryHint, changeSet, directEvidenceTests, extendedTests,
                coverageGaps, countsByTier, totalDistinct, omittedByTier, truncated, omittedCount,
                radiusTruncated, radiusOmittedCount, followupHandle, caveat, artifactGenerationId,
                graphGenerationId, packingEvidence, recallDiagnostics, delivery, testReferences);
    }

    /** Feature 259: a copy with the recall-lower-bound caveat(s) attached (additive). */
    public RecommendTestsResult withRecallDiagnostics(
            List<io.effective.retrieval.core.api.model.Diagnostic> recallDiagnostics) {
        return new RecommendTestsResult(status, recoveryHint, changeSet, directEvidenceTests, extendedTests,
                coverageGaps, countsByTier, totalDistinct, omittedByTier, truncated, omittedCount,
                radiusTruncated, radiusOmittedCount, followupHandle, caveat, artifactGenerationId,
                graphGenerationId, packingEvidence, recallDiagnostics, delivery, testReferences);
    }

    public RecommendTestsResult {
        changeSet = changeSet == null ? List.of() : List.copyOf(changeSet);
        directEvidenceTests = directEvidenceTests == null ? List.of() : List.copyOf(directEvidenceTests);
        extendedTests = extendedTests == null ? List.of() : List.copyOf(extendedTests);
        coverageGaps = coverageGaps == null ? List.of() : List.copyOf(coverageGaps);
        countsByTier = countsByTier == null ? Map.of() : Map.copyOf(countsByTier);
        omittedByTier = omittedByTier == null ? Map.of() : Map.copyOf(omittedByTier);
        recallDiagnostics = recallDiagnostics == null ? List.of() : List.copyOf(recallDiagnostics);
    }

    // ===== Status values + pinned recovery hints (086/151 STATUS_*/*_HINT precedent) =====

    /** The project is bound + indexed and the recommendation was materialized. */
    public static final String STATUS_OK = "ok";

    public static final String STATUS_DELIVERY_REFUSED = "recommend_tests.delivery_refused";

    /** Nothing is bound/indexed, or the snapshot is empty/unreadable/blank (the ONLY wholesale reject, C-2). */
    public static final String STATUS_NOT_INDEXED = "recommend_tests.not_indexed";

    /** {@code artifactIds} is empty/blank (a malformed request — NOT not_indexed, NOT a silent empty-ok). */
    public static final String STATUS_EMPTY_ARTIFACT_IDS = "validation.empty_artifact_ids";

    /** {@code artifactIds} (after dedup) exceeds the 50-member cap (a request-shape error, gate-2 O3). */
    public static final String STATUS_TOO_MANY_ARTIFACTS = "validation.too_many_artifacts";

    public static final String NOT_INDEXED_HINT =
            "No project is bound/indexed, or the snapshot is empty/unreadable; run `index` first.";

    public static final String EMPTY_ARTIFACT_IDS_HINT =
            "artifactIds is required and must be a non-empty list of change-set artifact ids.";

    public static final String TOO_MANY_ARTIFACTS_HINT =
            "artifactIds is capped at 50 members after dedup; split the change-set into smaller batches.";

    /** The mandatory honesty caveat (FR-012, Q5/I-5); never empty on an ok response. */
    public static final String CAVEAT =
            "The absence of a test in any tier means NO link was found in the graph, NEVER that no test "
            + "exists. Tiers are evidence-kind labels (no synthetic EXACT); same_method_as is the JOIN "
            + "mechanism, never a tier or a coverage confidence. This is enumeration, not a safety verdict.";

    public boolean ok() {
        return STATUS_OK.equals(status);
    }
}
