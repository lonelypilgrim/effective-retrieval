package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;

/**
 * Feature 531 (FR-015): the {@code diff} block of a diff-seeded {@code impact} reply. {@code headCommit} is
 * {@code WORKTREE} when the request omitted {@code headRef}. {@code unmapped} holds at most 100 entries;
 * {@code unmappedTotal} and {@code unmappedByReason} count all of them. {@code topFiles} is set only on an over-cap
 * refusal.
 */
public record DiffSummary(
        String baseCommit,
        String headCommit,
        int changedFiles,
        int mappedFiles,
        int unmappedFiles,
        int untrackedFiles,
        List<String> untrackedPaths,
        int seedCount,
        List<UnmappedRegion> unmapped,
        int unmappedTotal,
        Map<String, Integer> unmappedByReason,
        List<FileSeedCount> topFiles
) {
    public DiffSummary {
        untrackedPaths = untrackedPaths == null ? List.of() : List.copyOf(untrackedPaths);
        unmapped = unmapped == null ? List.of() : List.copyOf(unmapped);
        unmappedByReason = unmappedByReason == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(unmappedByReason));
        topFiles = topFiles == null || topFiles.isEmpty() ? null : List.copyOf(topFiles);
    }
}
