package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.structure.RelationshipSummary;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 230 — the PURE, deterministic builder of the additive {@link RelationshipSummary} ORIENTATION block
 * over the FULL pre-truncation relationship set (BOTH directions summed). No I/O, no state.
 *
 * <ul>
 *   <li>{@code total} = the exact full relationship count (FR-009).</li>
 *   <li>{@code byKind} = each relationship {@code type()} with its exact count, sorted count-DESC then
 *       kind-ASC (never HashMap order, O3); {@code total == sum(byKind.count)} (FR-010).</li>
 * </ul>
 */
public final class RelationshipSummaryBuilder {

    private RelationshipSummaryBuilder() {
    }

    /**
     * Build the summary over the FULL relationship set.
     *
     * @param fullRels the full pre-cap relationship set (both directions)
     * @return the summary, or {@code null} when the input is null/empty (so the tool omits the block)
     */
    public static RelationshipSummary build(List<StructureRelationship> fullRels) {
        if (fullRels == null || fullRels.isEmpty()) {
            return null;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (StructureRelationship rel : fullRels) {
            counts.merge(rel.type(), 1, Integer::sum);
        }
        List<RelationshipSummary.KindCount> byKind = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            byKind.add(new RelationshipSummary.KindCount(e.getKey(), e.getValue()));
        }
        byKind.sort(Comparator.comparingInt(RelationshipSummary.KindCount::count).reversed()
                .thenComparing(RelationshipSummary.KindCount::kind));
        return new RelationshipSummary(fullRels.size(), List.copyOf(byKind));
    }
}
