package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.runtime.coverage.TestCoverageView.ContainerCount;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageSummary;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.TopEntry;
import io.effective.retrieval.core.runtime.idutil.EnclosingClassIds;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 230 — the PURE, deterministic builder of the additive {@link CoverageSummary} ORIENTATION block,
 * computed over the FULL pre-truncation coverage set (the {@code all} list the read model holds BEFORE the
 * {@code MAX_COVERAGE_ENTRIES} cap). No I/O, no state.
 *
 * <ul>
 *   <li>{@code total} = the full entry count (FR-002).</li>
 *   <li>{@code byContainer} = each enclosing class with its exact count, sorted count-DESC then container-ASC
 *       (never HashMap order, O3), capped at {@link #TOP_N} with the honest distinct/omitted indicators
 *       (FR-003/FR-004).</li>
 *   <li>{@code topEntries} = {@code all.subList(0, min(TOP_N, size))} — the input is ALREADY sorted by the read
 *       model's {@code ENTRY_ORDER}, so NO second comparator is introduced (O1 / FR-006).</li>
 * </ul>
 *
 * <p>Container derivation reuses the SHARED {@link EnclosingClassIds#enclosingClassFqn(String)} parse (O2).
 */
public final class CoverageSummaryBuilder {

    /** Documented top-N cap for {@code byContainer} and {@code topEntries} (FR-017). */
    public static final int TOP_N = 10;

    private CoverageSummaryBuilder() {
    }

    /**
     * Build the summary over the FULL, ALREADY-{@code ENTRY_ORDER}-sorted entry list.
     *
     * @param sortedFullEntries the full pre-cap entry list, already sorted by the read-model ENTRY_ORDER
     * @return the summary, or {@code null} when the input is null/empty (so the tool omits the block — AC3)
     */
    public static CoverageSummary build(List<CoverageEntry> sortedFullEntries) {
        if (sortedFullEntries == null || sortedFullEntries.isEmpty()) {
            return null;
        }
        int total = sortedFullEntries.size();

        // byContainer: tally per enclosing class (insertion-order map for stability, then SORT — O3).
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CoverageEntry entry : sortedFullEntries) {
            String container = EnclosingClassIds.enclosingClassFqn(entry.targetId());
            counts.merge(container, 1, Integer::sum);
        }
        int distinctContainerCount = counts.size();
        List<ContainerCount> sortedContainers = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            sortedContainers.add(new ContainerCount(e.getKey(), e.getValue()));
        }
        sortedContainers.sort(Comparator.comparingInt(ContainerCount::count).reversed()
                .thenComparing(ContainerCount::container));
        List<ContainerCount> byContainer = sortedContainers.size() > TOP_N
                ? new ArrayList<>(sortedContainers.subList(0, TOP_N))
                : sortedContainers;
        int byContainerOmittedCount = distinctContainerCount - byContainer.size();

        // topEntries: subList of the already-sorted input (O1) — NO second comparator.
        int topN = Math.min(TOP_N, total);
        List<TopEntry> topEntries = new ArrayList<>(topN);
        for (int i = 0; i < topN; i++) {
            CoverageEntry entry = sortedFullEntries.get(i);
            topEntries.add(new TopEntry(entry.targetId(), entry.targetKind(), entry.evidence(),
                    entry.confidence()));
        }

        return new CoverageSummary(total, List.copyOf(byContainer), distinctContainerCount,
                byContainerOmittedCount, List.copyOf(topEntries));
    }
}
