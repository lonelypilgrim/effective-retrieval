package io.effective.retrieval.core.runtime.explain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 182 — an ordered proof path (modeled on 180's {@code RelationshipPath}). {@code aggregateBand}
 * is the band of the hop with the MINIMUM {@code Link.precedence} (R2; e.g. {@code [EXACT, MANUAL]} →
 * EXACT; never upgraded, never derived from {@code confidenceWeight}). {@code confidenceMix} counts hops
 * per band in the 180 canonical order {@code EXACT, INFERRED, HEURISTIC, MANUAL}. {@code confidenceWeight}
 * is the traversal's multiplicative {@code TraversePath.totalConfidence} — a numeric WEIGHT kept DISTINCT
 * from the band and NEVER used to derive it.
 */
public record ProofPath(
        List<ProofHop> hops,
        int pathLength,
        String aggregateBand,
        Map<String, Integer> confidenceMix,
        double confidenceWeight
) {
    public ProofPath {
        hops = List.copyOf(hops == null ? List.of() : hops);
        // LinkedHashMap preserves the 180 canonical key order; no Map.copyOf (173 hash-seed lesson).
        confidenceMix = confidenceMix == null
                ? Collections.unmodifiableMap(new LinkedHashMap<>())
                : Collections.unmodifiableMap(new LinkedHashMap<>(confidenceMix));
    }
}
