package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 169 — aggregate response confidence over a set of {@link TraceHop}s. The {@code lowest}
 * band is the weakest band present (the aggregate-lowest rule, RC-002/data-model.md): a single
 * advisory hop pulls the whole response's reported floor down, so an agent never reads the response
 * as more certain than its weakest evidence. Bands are emitted in a stable {@code EXACT, MANUAL,
 * INFERRED, HEURISTIC} key order; empty hop sets yield {@code null} bands.
 */
public record TraceResponseConfidence(Confidence highest, Confidence lowest, Map<String, Integer> countsByBand) {

    public TraceResponseConfidence {
        // Preserve the factory's stable EXACT,MANUAL,INFERRED,HEURISTIC insertion order. Map.copyOf
        // would return a JDK immutable map whose iteration order is hash-seed-dependent (varies per JVM
        // run), reintroducing the cross-run key-order non-determinism FR-018 forbids.
        countsByBand = countsByBand == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(countsByBand));
    }

    public static TraceResponseConfidence from(List<TraceHop> hops) {
        if (hops == null || hops.isEmpty()) {
            return new TraceResponseConfidence(null, null, Map.of());
        }
        Confidence highest = null;
        Confidence lowest = null;
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (TraceHop hop : hops) {
            Confidence band = hop.confidence();
            counts.merge(band.name(), 1, Integer::sum);
            if (highest == null || band.weight() > highest.weight()) {
                highest = band;
            }
            if (lowest == null || band.weight() < lowest.weight()) {
                lowest = band;
            }
        }
        // Stable, deterministic key order regardless of hop iteration order (FR-018).
        Map<String, Integer> ordered = new LinkedHashMap<>();
        for (Confidence band : List.of(Confidence.EXACT, Confidence.MANUAL, Confidence.INFERRED, Confidence.HEURISTIC)) {
            Integer count = counts.get(band.name());
            if (count != null) {
                ordered.put(band.name(), count);
            }
        }
        return new TraceResponseConfidence(highest, lowest, ordered);
    }
}
