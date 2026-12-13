package io.effective.retrieval.core.runtime.impact;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.KindCount;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 229 — the pure histogram builder over the FULL pre-pagination impacted hop set.
 *
 * <p>{@link #build(List)} counts impacted artifacts by {@link ImpactHop#artifactKind()} and emits a
 * {@link KindCount} list ordered by count DESC, then kind ASC. Accumulation uses a {@link TreeMap}
 * (kind-keyed) so emission is deterministic and never leaks HashMap iteration order. Returns
 * {@code null} on a null or empty input, so callers attach nothing and empty paths stay byte-identical.
 *
 * <p>Pure: no I/O, no graph access; deterministic from inputs alone.
 */
public final class ImpactKindHistogram {

    private static final Comparator<KindCount> COUNT_DESC_KIND_ASC =
            Comparator.comparingInt(KindCount::count).reversed()
                    .thenComparing(KindCount::kind);

    private ImpactKindHistogram() {
    }

    /**
     * Build the kind histogram over the full impacted set.
     *
     * @param impacted the FULL pre-pagination impacted hops (may be null/empty)
     * @return an ordered {@link KindCount} list (count DESC, kind ASC), or {@code null} when the
     *         input is null or empty
     */
    public static List<KindCount> build(List<ImpactHop> impacted) {
        if (impacted == null || impacted.isEmpty()) {
            return null;
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (ImpactHop hop : impacted) {
            // Defensive: enrichImpactHop guarantees a validated kind or "unknown", so this is unreachable
            // today. But ImpactHop canonicalizes a null kind to "" and KindCount rejects blank kinds, so a
            // future caller feeding unenriched hops must not detonate the whole impact query — coalesce
            // null/blank to "unknown" (matching the enrichment fallback) rather than throwing.
            String kind = hop.artifactKind();
            counts.merge(kind == null || kind.isBlank() ? "unknown" : kind, 1, Integer::sum);
        }
        List<KindCount> entries = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            entries.add(new KindCount(entry.getKey(), entry.getValue()));
        }
        entries.sort(COUNT_DESC_KIND_ASC);
        return List.copyOf(entries);
    }
}
