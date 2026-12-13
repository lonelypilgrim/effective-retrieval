package io.effective.retrieval.core.runtime.quality;

import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Feature 264: the pure, deterministic, offline aggregate behind the {@code linkResolution} block on the
 * {@code quality_report} MCP response. It reports, for the current generation, how many producer-emitted
 * links resolved into the navigable graph versus dropped at snapshot construction, plus a DENSE curated
 * recall-reason breakdown and a SPARSE per-link-type mirror — entirely as a function of the persisted
 * manifest's {@link IndexingValidationSummary}. No I/O, no network, no LLM, no heuristic, no throw.
 *
 * <p><b>Two complementary layers</b> (research R4 — never conflated): (1) the generated&rarr;graph
 * resolution delta ({@code droppedLinkCount = generated - graph}) with the fixed
 * {@link IndexingValidationSummary#LINK_COUNT_REASON}; and (2) producer-side recall reason counts over the
 * curated taxonomy. Layer (2) is NOT a decomposition of layer (1).
 *
 * <p><b>State precedence</b> (FR-004/FR-005/FR-014): a manifest lacking the persisted summary →
 * {@code manifest-summary-unavailable} (the broadest degraded cause, wins over legacy-null); else a
 * legacy manifest with {@code graphLinkCount == null} → {@code legacy-manifest-no-graph-link-count}; else a
 * reconciliation-invalid {@code graph > generated} → {@code invariant-violation-graph-exceeds-generated}
 * (defensive — never a rate &gt; {@code "1.000"}, never a throw); else if {@code generated == 0 ∧ graph == 0}
 * → available with the {@code "n/a"} zero-denominator sentinel; else available with the computed rate.
 */
public final class LinkResolutionReadModel {

    /** Zero-denominator / unavailable resolution-rate string sentinel (mirrors the {@code "Infinity"} style). */
    public static final String RATE_NOT_AVAILABLE = "n/a";

    // Stable, distinguishable unavailableReason strings (FR-005/FR-006/FR-014).
    public static final String REASON_LEGACY_NO_GRAPH = "legacy-manifest-no-graph-link-count";
    public static final String REASON_SUMMARY_UNAVAILABLE = "manifest-summary-unavailable";
    public static final String REASON_NOT_INDEXED = "not-indexed";
    public static final String REASON_MANIFEST_CORRUPT = "manifest-corrupt";
    public static final String REASON_INVARIANT_VIOLATION = "invariant-violation-graph-exceeds-generated";

    /**
     * The curated, source-verified recall reason-code taxonomy (research R3), sorted. An OPEN list of
     * namespaced strings — NOT a closed core enum (Principle II). The dense {@code reasonCounts} map keys
     * over exactly this set; each value is {@code diagnosticCounts.getOrDefault(code, 0)}. The reserved
     * {@code java-parse.external_targets_unresolved} is declared-but-not-yet-emitted, so it deterministically
     * reads {@code 0} until a producer emits it (FR-013).
     */
    public static final List<String> CURATED_RECALL_REASON_CODES = List.of(
            "java-parse.external_targets_unresolved",
            "java.call_receiver_unresolved",
            "java.external_dependency_target",
            "java.parse.call.missing-from-graph",
            "java.parse.call.unmapped-target",
            "java.recall.typed-miss");

    /**
     * Feature 264 (FR-009 / US3): the fixture-pinned minimum acceptable resolution rate for the regression
     * gate. A conservative floor a fixed margin below the baseline fixture's known-good rate (baseline
     * {@code 0.800} → {@code 0.700}), so ordinary determinism holds but a real link drop on the fixture
     * crosses it. Compared against the PRE-FORMAT numeric rate (not the {@code %.3f} string). Mirrors
     * {@code FindUnreferencedReadModel.HIGH_ZERO_INCOMING_FRACTION_THRESHOLD}: a single tested constant, a
     * fixture regression detector — NOT a hard floor on arbitrary real corpora.
     */
    public static final double MIN_RESOLUTION_RATE_FIXTURE = 0.700d;

    /**
     * The {@code linkResolution} aggregate result. {@code resolutionRateValue} is the PRE-FORMAT numeric
     * rate ({@code null} whenever {@code resolutionRate} is the {@code "n/a"} sentinel) used by the
     * regression gate; {@code resolutionRate} is its deterministic {@code %.3f}/{@code Locale.ROOT}
     * rendering. Maps are immutable, key-sorted.
     */
    public record LinkResolution(
            boolean available,
            String unavailableReason,
            String generationId,
            Integer generatedLinkCount,
            Integer graphLinkCount,
            Integer droppedLinkCount,
            String resolutionRate,
            Double resolutionRateValue,
            String droppedReason,
            Map<String, Integer> reasonCounts,
            Map<String, Integer> byLinkType) {

        public LinkResolution {
            // Order-preserving immutable copies: the maps are emitted with deterministic (curated / sorted)
            // key order (FR-010/FR-013), so a plain Map.copyOf (which does NOT preserve order) is wrong here.
            reasonCounts = unmodifiableOrdered(reasonCounts);
            byLinkType = unmodifiableOrdered(byLinkType);
        }

        private static Map<String, Integer> unmodifiableOrdered(Map<String, Integer> source) {
            if (source == null || source.isEmpty()) {
                return Map.of();
            }
            return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(source));
        }
    }

    /** Happy/zero/degraded computation over a loaded summary (non-lacks-summary). */
    public LinkResolution fromSummary(IndexingValidationSummary summary) {
        return fromSummary(summary, false);
    }

    /**
     * Happy/zero/degraded computation over a loaded summary, with the explicit
     * {@code lacksPersistedSummary} flag (the broadest degraded cause). Both degraded branches still emit
     * the generationId, the reported generatedLinkCount, the DENSE reasonCounts, and the SPARSE byLinkType
     * (degraded &ne; empty).
     */
    public LinkResolution fromSummary(IndexingValidationSummary summary, boolean lacksPersistedSummary) {
        Map<String, Integer> reasonCounts = denseReasonCounts(summary.diagnosticCounts());
        Map<String, Integer> byLinkType = sparseByLinkType(summary.linkTypeCounts());
        if (lacksPersistedSummary) {
            return degraded(REASON_SUMMARY_UNAVAILABLE, summary.generationId(),
                    summary.generatedLinkCount(), reasonCounts, byLinkType);
        }
        if (summary.graphLinkCount() == null) {
            return degraded(REASON_LEGACY_NO_GRAPH, summary.generationId(),
                    summary.generatedLinkCount(), reasonCounts, byLinkType);
        }
        return fromCounts(summary.generationId(), summary.generatedLinkCount(), summary.graphLinkCount(),
                summary.diagnosticCounts(), summary.linkTypeCounts());
    }

    /**
     * The defensive raw-count entry point (FR-014). When handed identity-violating counts
     * ({@code graph > generated}) it returns the {@code invariant-violation-graph-exceeds-generated}
     * unavailable result (never a rate &gt; {@code "1.000"}, never a throw) while still emitting the dense
     * reasonCounts / sparse byLinkType from the supplied maps. Otherwise it computes the available result.
     */
    public LinkResolution fromCounts(String generationId, int generated, int graph,
            Map<String, Integer> diagnosticCounts, Map<String, Integer> byLinkTypeSource) {
        Map<String, Integer> byLinkType = sparseByLinkType(byLinkTypeSource);
        if (graph > generated) {
            // FR-013/FR-014: dense reasonCounts only when maps were actually in hand; {@code {}} when none.
            // (Unlike the valid branches below — those always densify because a summary was loaded.)
            boolean mapsInHand = diagnosticCounts != null && !diagnosticCounts.isEmpty();
            Map<String, Integer> reasonCounts = mapsInHand ? denseReasonCounts(diagnosticCounts) : Map.of();
            return new LinkResolution(false, REASON_INVARIANT_VIOLATION, generationId,
                    generated, null, null, RATE_NOT_AVAILABLE, null, null, reasonCounts, byLinkType);
        }
        Map<String, Integer> reasonCounts = denseReasonCounts(diagnosticCounts);
        int dropped = generated - graph;
        if (generated == 0) {
            // Reconciliation-valid zero-denominator (graph == 0 too): available with the "n/a" sentinel.
            return new LinkResolution(true, null, generationId, 0, 0, 0,
                    RATE_NOT_AVAILABLE, null, null, reasonCounts, byLinkType);
        }
        double rateValue = (double) graph / (double) generated;
        String droppedReason = dropped > 0 ? IndexingValidationSummary.LINK_COUNT_REASON : null;
        return new LinkResolution(true, null, generationId, generated, graph, dropped,
                formatRate(rateValue), rateValue, droppedReason, reasonCounts, byLinkType);
    }

    /** FR-006: not-indexed (no manifest on disk) — null identity, {@code "n/a"} rate, empty maps. */
    public static LinkResolution notIndexed() {
        return unavailableNoSummary(REASON_NOT_INDEXED);
    }

    /** A pending or damaged publication cannot attest the candidate manifest's counts. */
    public static LinkResolution incompletePublication() {
        return unavailableNoSummary("publication-incomplete");
    }

    /** FR-006: corrupt/unparseable manifest — same null/empty shape as not-indexed. */
    public static LinkResolution corrupt() {
        return unavailableNoSummary(REASON_MANIFEST_CORRUPT);
    }

    /**
     * Feature 264 (FR-009 / US3): the single boolean gate predicate the regression test (and any future
     * build gate) calls against the PRE-FORMAT numeric resolution rate. {@code true} iff
     * {@code rate >= MIN_RESOLUTION_RATE_FIXTURE}.
     */
    public static boolean meetsFixtureThreshold(double rate) {
        return rate >= MIN_RESOLUTION_RATE_FIXTURE;
    }

    private static LinkResolution unavailableNoSummary(String reason) {
        return new LinkResolution(false, reason, null, null, null, null,
                RATE_NOT_AVAILABLE, null, null, Map.of(), Map.of());
    }

    private static LinkResolution degraded(String reason, String generationId, Integer generatedLinkCount,
            Map<String, Integer> reasonCounts, Map<String, Integer> byLinkType) {
        return new LinkResolution(false, reason, generationId, generatedLinkCount, null, null,
                RATE_NOT_AVAILABLE, null, null, reasonCounts, byLinkType);
    }

    /** Dense curated taxonomy with explicit {@code 0}s, keys in the curated sorted order (FR-013). */
    private static Map<String, Integer> denseReasonCounts(Map<String, Integer> diagnosticCounts) {
        Map<String, Integer> source = diagnosticCounts == null ? Map.of() : diagnosticCounts;
        LinkedHashMap<String, Integer> dense = new LinkedHashMap<>();
        for (String code : CURATED_RECALL_REASON_CODES) {
            dense.put(code, source.getOrDefault(code, 0));
        }
        return dense;
    }

    /** Sparse mirror of {@code linkTypeCounts}, key-sorted; an absent link type stays absent (never 0). */
    private static Map<String, Integer> sparseByLinkType(Map<String, Integer> linkTypeCounts) {
        if (linkTypeCounts == null || linkTypeCounts.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, Integer> sorted = new LinkedHashMap<>();
        linkTypeCounts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    private static String formatRate(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
