package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Feature 531 (FR-014, plan D6): maps the changed lines of one file's mapped side to the innermost indexed artifact
 * spans. Pure.
 */
public final class HunkSeedMapper {

    /** Seeds (artifact id → the ranges that seeded it, in line order) and the regions that seeded nothing. */
    public record Mapping(Map<String, List<SeedRange>> seeds, List<UnmappedRegion> unmapped) {
    }

    private HunkSeedMapper() {
    }

    /**
     * @param side            {@code BASE} or {@code HEAD}: which side's line numbers the hunks are read on
     * @param lineCount       the mapped side's line count (a zero-width point at a file end has one neighbour)
     * @param spans           the file's spans, shortest first
     * @param declaresMembers true for an artifact that declares members (a zero-width point in it seeds nothing)
     */
    public static Mapping map(String path, String side, List<UnifiedDiffParser.Hunk> hunks, int lineCount,
            List<ArtifactSpanIndex.Span> spans, Predicate<String> declaresMembers) {
        boolean base = "BASE".equals(side);
        Map<String, List<SeedRange>> seeds = new TreeMap<>();
        List<UnmappedRegion> unmapped = new ArrayList<>();
        for (UnifiedDiffParser.Hunk hunk : hunks) {
            int start = base ? hunk.oldStart() : hunk.newStart();
            int count = base ? hunk.oldCount() : hunk.newCount();
            if (count > 0) {
                for (int line = start; line < start + count; line++) {
                    List<String> innermost = innermost(spans, line, line);
                    if (innermost.isEmpty()) {
                        addUnmapped(unmapped, new UnmappedRegion(path, side, line, line, NO_SPAN, null));
                    } else {
                        for (String id : innermost) {
                            addSeed(seeds, id, new SeedRange(path, side, line, line));
                        }
                    }
                }
                continue;
            }
            point(path, side, start, lineCount, spans, declaresMembers, seeds, unmapped);
        }
        unmapped.sort(java.util.Comparator.comparing(UnmappedRegion::startLine));
        return new Mapping(seeds, List.copyOf(unmapped));
    }

    private static final String NO_SPAN = "NO_ARTIFACT_SPAN";
    private static final String POINT_IN_TYPE_BODY = "POINT_IN_TYPE_BODY";

    /**
     * A zero-width point after line {@code c}: its neighbours are {@code c} and {@code c + 1} (only the one that
     * exists at a file end). The innermost artifact containing both is seeded unless it declares members.
     */
    private static void point(String path, String side, int c, int lineCount, List<ArtifactSpanIndex.Span> spans,
            Predicate<String> declaresMembers, Map<String, List<SeedRange>> seeds, List<UnmappedRegion> unmapped) {
        int anchor = Math.max(c, 1);
        int low = c < 1 ? 1 : c;
        int high = c + 1 > lineCount ? low : c + 1;
        if (c < 1 && lineCount < 1) {
            addUnmapped(unmapped, new UnmappedRegion(path, side, anchor, anchor, NO_SPAN, null));
            return;
        }
        List<String> innermost = innermost(spans, Math.min(low, high), Math.max(low, high));
        if (innermost.isEmpty()) {
            addUnmapped(unmapped, new UnmappedRegion(path, side, anchor, anchor, NO_SPAN, null));
            return;
        }
        List<String> seeded = innermost.stream().filter(id -> !declaresMembers.test(id)).toList();
        if (seeded.isEmpty()) {
            unmapped.add(new UnmappedRegion(path, side, anchor, anchor, POINT_IN_TYPE_BODY, innermost.getFirst()));
            return;
        }
        for (String id : seeded) {
            addSeed(seeds, id, new SeedRange(path, side, anchor, anchor));
        }
    }

    /** Every artifact sharing the smallest span that contains {@code from..to} (spans are shortest first). */
    private static List<String> innermost(List<ArtifactSpanIndex.Span> spans, int from, int to) {
        List<String> ids = new ArrayList<>();
        int length = -1;
        for (ArtifactSpanIndex.Span span : spans) {
            if (length >= 0 && span.length() > length) {
                break;
            }
            if (span.startLine() <= from && span.endLine() >= to) {
                length = span.length();
                ids.add(span.artifactId());
            }
        }
        return ids;
    }

    /** Appends a range, merging it into the previous one when they touch (ranges arrive in line order). */
    private static void addSeed(Map<String, List<SeedRange>> seeds, String id, SeedRange range) {
        List<SeedRange> ranges = seeds.computeIfAbsent(id, k -> new ArrayList<>());
        if (!ranges.isEmpty()) {
            SeedRange last = ranges.getLast();
            if (range.startLine() <= last.endLine() + 1 && range.endLine() >= last.startLine() - 1) {
                ranges.set(ranges.size() - 1, new SeedRange(last.path(), last.side(),
                        Math.min(last.startLine(), range.startLine()), Math.max(last.endLine(), range.endLine())));
                return;
            }
        }
        ranges.add(range);
    }

    /** Appends a {@code NO_ARTIFACT_SPAN} region, merging it into the previous one when they touch. */
    private static void addUnmapped(List<UnmappedRegion> unmapped, UnmappedRegion region) {
        if (!unmapped.isEmpty()) {
            UnmappedRegion last = unmapped.getLast();
            if (NO_SPAN.equals(last.reason()) && region.startLine() <= last.endLine() + 1
                    && region.endLine() >= last.startLine() - 1) {
                unmapped.set(unmapped.size() - 1, new UnmappedRegion(last.path(), last.side(),
                        Math.min(last.startLine(), region.startLine()), Math.max(last.endLine(), region.endLine()),
                        NO_SPAN, null));
                return;
            }
        }
        unmapped.add(region);
    }
}
