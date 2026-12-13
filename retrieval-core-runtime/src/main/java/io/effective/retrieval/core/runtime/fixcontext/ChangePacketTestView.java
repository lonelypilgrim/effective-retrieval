package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 168 (D3, data-model §ChangePacketTestView) — the SINGLE reconciled test authority built BY VALUE from
 * a singleton {@link RecommendTestsResult} (152). REPLACES the legacy fix-context {@code coverage} +
 * {@code coverageGap} on the evolved surfaces; the agent never sees two disagreeing test views.
 *
 * <p>Carries the 152 evidence-kind tiers + the mandatory {@link RecommendTestsResult#CAVEAT} VERBATIM (no
 * synthetic EXACT, no "Tier1..4"). The reconciled {@link #coverageGap} := there is NO {@code call-evidence}
 * test (i.e. {@link #mandatoryTests()} is empty) — naming-only (HEURISTIC {@code class-naming}) coverage does
 * NOT count as real coverage, so a naming-only-covered method flips the legacy {@code coverageGap=false} to
 * {@code true} (the OWNED C2 flip; 149/151 no-synthetic-EXACT honesty). The legacy
 * {@code coverage.entries().isEmpty()} counts the naming-only HEURISTIC hit as coverage; this reconciled flag
 * does not.
 *
 * <p>Embedded {@code countsByTier}/{@code omittedByTier} are copied into SORTED-key maps for byte-identity (I3);
 * the source {@link RecommendTestsResult} stores them as unordered {@code Map.copyOf}.
 *
 * @param directEvidenceTests  call-evidence + class-naming tiers, verbatim
 * @param extendedTests        impact-radius tier, verbatim
 * @param coverageGaps         first-class per-artifact coverage gaps, verbatim
 * @param coverageGap          reconciled := no call-evidence test present (the mandatory call-evidence test
 *                             tier is empty); class-naming (HEURISTIC) hits do NOT count, so a naming-only
 *                             {@code directEvidenceTests} (non-empty) still yields {@code coverageGap=true}
 * @param caveat               the mandatory 152 honesty caveat, verbatim (non-empty)
 * @param countsByTier         per-tier output counts (sorted-key)
 * @param omittedByTier        per-tier omission counts (sorted-key)
 * @param artifactGenerationId freshness, preserved (RC-004)
 * @param graphGenerationId    freshness, preserved (RC-004)
 * @param status               echoed {@link RecommendTestsResult#status()}
 */
public record ChangePacketTestView(
        List<RecommendedTest> directEvidenceTests,
        List<RecommendedTest> extendedTests,
        List<CoverageGap> coverageGaps,
        boolean coverageGap,
        String caveat,
        Map<String, Integer> countsByTier,
        Map<String, Integer> omittedByTier,
        String artifactGenerationId,
        String graphGenerationId,
        String status
) {
    public ChangePacketTestView {
        directEvidenceTests = directEvidenceTests == null ? List.of() : List.copyOf(directEvidenceTests);
        extendedTests = extendedTests == null ? List.of() : List.copyOf(extendedTests);
        coverageGaps = coverageGaps == null ? List.of() : List.copyOf(coverageGaps);
        countsByTier = sortedIntMap(countsByTier);
        omittedByTier = sortedIntMap(omittedByTier);
    }

    /**
     * Reconcile a singleton {@link RecommendTestsResult} into the single test view (D3). The reconciled
     * {@code coverageGap} is true when there is NO {@code call-evidence} test (the owned C2 flip): a naming-only
     * (class-naming) hit does not count as real coverage.
     */
    public static ChangePacketTestView from(RecommendTestsResult result) {
        boolean hasCallEvidence = result.directEvidenceTests().stream()
                .anyMatch(t -> t.tier() == Tier.CALL_EVIDENCE);
        return new ChangePacketTestView(
                result.directEvidenceTests(),
                result.extendedTests(),
                result.coverageGaps(),
                !hasCallEvidence,
                result.caveat(),
                result.countsByTier(),
                result.omittedByTier(),
                result.artifactGenerationId(),
                result.graphGenerationId(),
                result.status());
    }

    /**
     * Feature 172 — a PURE projection bounding the EMBEDDED testView to a deterministic top-{@code k}-per-banner-
     * tier prefix. Leans the EXISTING {@code directEvidenceTests}/{@code extendedTests} lists IN PLACE off the
     * already-{@code BANNER_THEN_RANK}-sorted head (research R0): keep the first {@code min(k, n)}
     * {@code CALL_EVIDENCE} then the first {@code min(k, m)} {@code CLASS_NAMING} (preserving the banding), and
     * the first {@code min(k, e)} {@code IMPACT_RADIUS} in {@code extendedTests}. Every OTHER field —
     * {@code coverageGap}, {@code countsByTier}, {@code omittedByTier}, {@code caveat}, {@code coverageGaps},
     * gen-ids, {@code status} — is carried VERBATIM through the SAME canonical ctor (NO new record components,
     * NO recompute of {@code coverageGap}; the embedded omitted-accounting + follow-up are COMPUTED at the wire
     * render, not stored here). Deterministic: the prefix is a stable top-K with the {@code RANK_ORDER}
     * {@code testId}-ASC tiebreak already baked into the input order.
     */
    public ChangePacketTestView embedded(int k) {
        List<RecommendedTest> leanedDirect = new java.util.ArrayList<>(
                topPerTier(directEvidenceTests, Tier.CALL_EVIDENCE, k));
        leanedDirect.addAll(topPerTier(directEvidenceTests, Tier.CLASS_NAMING, k));
        List<RecommendedTest> leanedExtended = topPerTier(extendedTests, Tier.IMPACT_RADIUS, k);
        return new ChangePacketTestView(leanedDirect, leanedExtended, coverageGaps, coverageGap, caveat,
                countsByTier, omittedByTier, artifactGenerationId, graphGenerationId, status);
    }

    /** The first {@code min(k, count)} entries of {@code tests} whose tier == {@code tier}, in arrival order. */
    private static List<RecommendedTest> topPerTier(List<RecommendedTest> tests, Tier tier, int k) {
        List<RecommendedTest> out = new java.util.ArrayList<>();
        for (RecommendedTest t : tests) {
            if (t.tier() == tier) {
                out.add(t);
                if (out.size() == k) {
                    break;
                }
            }
        }
        return out;
    }

    /** The mandatory Tier-1 tests = {@code directEvidenceTests} filtered to the {@code call-evidence} kind. */
    public List<RecommendedTest> mandatoryTests() {
        return directEvidenceTests.stream()
                .filter(t -> t.tier() == Tier.CALL_EVIDENCE)
                .toList();
    }

    private static Map<String, Integer> sortedIntMap(Map<String, Integer> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        return new LinkedHashMap<>(new TreeMap<>(map));
    }
}
