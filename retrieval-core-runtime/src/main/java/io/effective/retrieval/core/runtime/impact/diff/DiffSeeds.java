package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;

import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.FileSeedCount;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.runtime.index.FileFactCache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Feature 531 (FR-013, FR-014, plan D6): turns a read diff into seeds and unmapped regions. For each file it decides
 * the side by content (the indexed hash against each side's bytes), then maps that side's changed lines.
 */
public final class DiffSeeds {

    /** Seeds (ascending id → ranges), every unmapped region (path, then line order), and the file counts. */
    public record Result(Map<String, List<SeedRange>> seeds, List<UnmappedRegion> unmapped, int changedFiles,
            int mappedFiles, int unmappedFiles) {
    }

    private DiffSeeds() {
    }

    private static final int UNMAPPED_LIMIT = 100;
    private static final int TOP_FILES_LIMIT = 20;
    private static final Comparator<UnmappedRegion> REGION_ORDER = Comparator.comparing(UnmappedRegion::path)
            .thenComparing(r -> r.startLine() == null ? 0 : r.startLine());
    /** FR-007: an origin's ranges are listed in path, then line order, whatever order git listed the files in. */
    private static final Comparator<SeedRange> RANGE_ORDER = Comparator.comparing(SeedRange::path)
            .thenComparingInt(SeedRange::startLine).thenComparingInt(SeedRange::endLine);

    public static Result compute(List<UnifiedDiffParser.FileDiff> files,
            Map<UnifiedDiffParser.FileDiff, GitDiffReader.FileContent> contents, Function<String, String> indexedHash,
            ArtifactSpanIndex spans, Predicate<String> declaresMembers) {
        Map<String, List<SeedRange>> seeds = new TreeMap<>();
        List<UnmappedRegion> unmapped = new ArrayList<>();
        int mapped = 0;
        int unmappedFiles = 0;
        for (UnifiedDiffParser.FileDiff file : files) {
            String displayPath = file.newPath() != null ? file.newPath() : file.oldPath();
            String reason = switch (file.kind()) {
                case BINARY -> "BINARY";
                case SUBMODULE -> "SUBMODULE";
                case MODE_ONLY -> "MODE_ONLY";
                case TEXT -> null;
            };
            GitDiffReader.FileContent content = contents.get(file);
            if (reason == null && content != null && content.tooLarge()) {
                reason = "TOO_LARGE";
            }
            String side = null;
            if (reason == null) {
                String headHash = file.newPath() == null ? null : indexedHash.apply(file.newPath());
                String baseHash = file.oldPath() == null ? null : indexedHash.apply(file.oldPath());
                if (headHash == null && baseHash == null) {
                    reason = "NOT_INDEXED";
                } else if (file.hunks().isEmpty()) {
                    side = "HEAD";
                } else if (headHash != null && content != null && content.head() != null
                        && headHash.equals(FileFactCache.contentHash(content.head()))) {
                    side = "HEAD";
                } else if (baseHash != null && content != null && content.base() != null
                        && baseHash.equals(FileFactCache.contentHash(content.base()))) {
                    side = "BASE";
                } else {
                    reason = "STALE_FILE";
                }
            }
            if (reason != null) {
                unmappedFiles++;
                unmapped.add(new UnmappedRegion(displayPath, null, null, null, reason, null));
                continue;
            }
            mapped++;
            if (file.hunks().isEmpty()) {
                continue;
            }
            boolean head = "HEAD".equals(side);
            String path = head ? file.newPath() : file.oldPath();
            byte[] bytes = head ? content.head() : content.base();
            HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(path, side, file.hunks(), lineCount(bytes),
                    spans.forPath(path), declaresMembers);
            mapping.seeds().forEach((id, ranges) -> seeds.computeIfAbsent(id, k -> new ArrayList<>()).addAll(ranges));
            unmapped.addAll(mapping.unmapped());
        }
        Map<String, List<SeedRange>> ordered = new TreeMap<>();
        seeds.forEach((id, ranges) -> ordered.put(id, ranges.stream().sorted(RANGE_ORDER).toList()));
        unmapped.sort(REGION_ORDER);
        return new Result(ordered, List.copyOf(unmapped), files.size(), mapped, unmappedFiles);
    }

    /** Lines in {@code bytes}: newline count, plus one for a final line without a newline. */
    static int lineCount(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return 0;
        }
        int lines = 0;
        for (byte b : bytes) {
            if (b == '\n') {
                lines++;
            }
        }
        return bytes[bytes.length - 1] == '\n' ? lines : lines + 1;
    }

    /** At most {@link io.effective.retrieval.core.api.model.ImpactOrigin#SEEDED_BY_CAP} ranges, and the total only when cut. */
    public record Capped(List<SeedRange> ranges, Integer total) {
    }

    /** Cuts one origin's merged seed ranges (path, then line order) to the served cap. */
    public static Capped cap(List<SeedRange> ranges) {
        if (ranges.size() <= ImpactOrigin.SEEDED_BY_CAP) {
            return new Capped(List.copyOf(ranges), null);
        }
        return new Capped(List.copyOf(ranges.subList(0, ImpactOrigin.SEEDED_BY_CAP)), ranges.size());
    }

    /**
     * The served {@code diff} block: the unmapped list cut at 100 (path, then line order) with the exact total and
     * per-reason histogram, and {@code topFiles} (≤ 20, by distinct seeds, then path) only when {@code refused}.
     */
    public static DiffSummary summarize(Result result, String baseCommit, String headCommit, int untrackedFiles,
            List<String> untrackedPaths, boolean refused) {
        Map<String, Integer> byReason = new TreeMap<>();
        result.unmapped().forEach(r -> byReason.merge(r.reason(), 1, Integer::sum));
        List<UnmappedRegion> listed = result.unmapped().size() <= UNMAPPED_LIMIT ? result.unmapped()
                : result.unmapped().subList(0, UNMAPPED_LIMIT);
        return new DiffSummary(baseCommit, headCommit, result.changedFiles(), result.mappedFiles(),
                result.unmappedFiles(), untrackedFiles, untrackedPaths, result.seeds().size(), listed,
                result.unmapped().size(), byReason, refused ? topFiles(result) : null);
    }

    /** Files by distinct seeded artifacts (descending), then path; at most 20. */
    private static List<FileSeedCount> topFiles(Result result) {
        Map<String, Set<String>> byFile = new HashMap<>();
        result.seeds().forEach((id, ranges) -> ranges.forEach(
                r -> byFile.computeIfAbsent(r.path(), k -> new TreeSet<>()).add(id)));
        return byFile.entrySet().stream()
                .map(e -> new FileSeedCount(e.getKey(), e.getValue().size()))
                .sorted(Comparator.comparingInt(FileSeedCount::seeds).reversed().thenComparing(FileSeedCount::path))
                .limit(TOP_FILES_LIMIT)
                .toList();
    }
}
