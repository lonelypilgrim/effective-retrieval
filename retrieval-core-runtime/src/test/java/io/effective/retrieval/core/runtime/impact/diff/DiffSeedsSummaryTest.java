package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.FileSeedCount;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.FileContent;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.FileDiff;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Kind;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (FR-013, FR-015, plan D6): side precedence, whole-file reasons, the file-count invariant, and the
 * served {@code diff} block's bounds ({@code unmapped} at 100, {@code topFiles} at 20, {@code seededBy} at 5) beyond
 * the cases {@link DiffSeedsTest} pins.
 */
class DiffSeedsSummaryTest {

    private static final String PATH = "src/p/M.java";
    private static final String OLD = "src/p/Old.java";
    private static final String R_PATH = "src/p/R.java";
    private static final String M = "java.method:p.M#m()";
    private static final String OLD_M = "java.method:p.Old#o()";
    private static final byte[] BASE = lines(9, "base");
    private static final byte[] HEAD = lines(9, "head");
    private static final FileDiff CHANGE = new FileDiff(PATH, PATH, Kind.TEXT, List.of(new Hunk(3, 1, 4, 1)));

    @Test
    void aPureRenameIsMappedAndSeedsNothing() {
        FileDiff rename = new FileDiff("src/p/Was.java", "src/p/Now.java", Kind.TEXT, List.of());

        DiffSeeds.Result result = DiffSeeds.compute(List.of(rename), Map.of(), Map.of("src/p/Now.java", "h")::get,
                spans(), id -> false);

        assertThat(result).isEqualTo(new DiffSeeds.Result(Map.of(), List.of(), 1, 1, 0));
    }

    @Test
    void aPureRenameWhosePathsTheIndexNeverSawIsNotIndexedUnderItsNewPath() {
        FileDiff rename = new FileDiff("src/p/Was.java", "src/p/Now.java", Kind.TEXT, List.of());

        DiffSeeds.Result result = DiffSeeds.compute(List.of(rename), Map.of(), p -> null, spans(), id -> false);

        assertThat(result.unmapped()).containsExactly(wholeFile("src/p/Now.java", "NOT_INDEXED"));
        assertThat(result.mappedFiles()).isZero();
        assertThat(result.unmappedFiles()).isEqualTo(1);
    }

    @Test
    void aDeletedFileIsMappedOnTheBaseSideUnderItsOldPath() {
        FileDiff deleted = new FileDiff(OLD, null, Kind.TEXT, List.of(new Hunk(1, 9, 0, 0)));

        DiffSeeds.Result result = compute(deleted, new FileContent(BASE, null, false), Map.of(OLD, hash(BASE)));

        assertThat(result.seeds()).containsExactly(Map.entry(OLD_M, List.of(new SeedRange(OLD, "BASE", 2, 8))));
        assertThat(result.unmapped()).containsExactly(
                new UnmappedRegion(OLD, "BASE", 1, 1, "NO_ARTIFACT_SPAN", null),
                new UnmappedRegion(OLD, "BASE", 9, 9, "NO_ARTIFACT_SPAN", null));
        assertThat(result.mappedFiles()).isEqualTo(1);
        assertThat(result.unmappedFiles()).isZero();
    }

    @Test
    void whenBothSidesMatchTheirIndexedHashesTheHeadSideWins() {
        FileDiff rename = new FileDiff(OLD, PATH, Kind.TEXT, List.of(new Hunk(3, 1, 4, 1)));

        DiffSeeds.Result result = compute(rename, new FileContent(BASE, HEAD, false),
                Map.of(PATH, hash(HEAD), OLD, hash(BASE)));

        assertThat(result.seeds()).containsExactly(Map.entry(M, List.of(new SeedRange(PATH, "HEAD", 4, 4))));
    }

    @Test
    void aStaleHeadHashFallsBackToAMatchingBaseUnderTheBasePath() {
        FileDiff rename = new FileDiff(OLD, PATH, Kind.TEXT, List.of(new Hunk(3, 1, 4, 1)));

        DiffSeeds.Result result = compute(rename, new FileContent(BASE, HEAD, false),
                Map.of(PATH, hash(lines(9, "other")), OLD, hash(BASE)));

        assertThat(result.seeds()).containsExactly(Map.entry(OLD_M, List.of(new SeedRange(OLD, "BASE", 3, 3))));
    }

    @Test
    void aChangedFileWhoseContentWasNotReadIsStaleNeverAGuessedSide() {
        DiffSeeds.Result result = compute(CHANGE, null, Map.of(PATH, hash(HEAD)));

        assertThat(result.seeds()).isEmpty();
        assertThat(result.unmapped()).containsExactly(wholeFile(PATH, "STALE_FILE"));
    }

    @Test
    void tooLargeIsDecidedBeforeTheIndexLookupAndAfterTheKind() {
        DiffSeeds.Result unindexed = compute(CHANGE, new FileContent(null, null, true), Map.of());
        FileDiff binary = new FileDiff(PATH, PATH, Kind.BINARY, List.of());
        DiffSeeds.Result binaryTooLarge = compute(binary, new FileContent(null, null, true), Map.of());

        assertThat(unindexed.unmapped()).containsExactly(wholeFile(PATH, "TOO_LARGE"));
        assertThat(binaryTooLarge.unmapped()).containsExactly(wholeFile(PATH, "BINARY"));
    }

    @Test
    void aMixedDiffCountsEveryFileOnceAndSortsRegionsByPathThenLine() {
        FileDiff stale = new FileDiff(R_PATH, R_PATH, Kind.TEXT, List.of(new Hunk(2, 1, 2, 1)));
        FileDiff binary = new FileDiff("img.png", "img.png", Kind.BINARY, List.of());
        FileDiff unindexed = new FileDiff("gen/x.txt", "gen/x.txt", Kind.TEXT, List.of(new Hunk(1, 1, 1, 1)));
        FileDiff deleted = new FileDiff(OLD, null, Kind.TEXT, List.of(new Hunk(1, 9, 0, 0)));
        FileDiff rename = new FileDiff("src/p/Was.java", "src/p/Now.java", Kind.TEXT, List.of());
        Map<FileDiff, FileContent> contents = new HashMap<>();
        contents.put(stale, new FileContent(BASE, HEAD, false));
        contents.put(unindexed, new FileContent(BASE, HEAD, false));
        contents.put(deleted, new FileContent(BASE, null, false));
        contents.put(CHANGE, new FileContent(BASE, HEAD, false));
        Map<String, String> hashes = Map.of(R_PATH, hash(lines(9, "other")), OLD, hash(BASE), "src/p/Now.java", "h",
                PATH, hash(HEAD));

        DiffSeeds.Result result = DiffSeeds.compute(List.of(stale, binary, unindexed, deleted, rename, CHANGE),
                contents, hashes::get, spans(), id -> false);
        DiffSummary summary = DiffSeeds.summarize(result, "b1", "h1", 0, List.of(), false);

        assertThat(result.seeds()).containsExactly(
                Map.entry(M, List.of(new SeedRange(PATH, "HEAD", 4, 4))),
                Map.entry(OLD_M, List.of(new SeedRange(OLD, "BASE", 2, 8))));
        assertThat(result.unmapped()).containsExactly(
                wholeFile("gen/x.txt", "NOT_INDEXED"),
                wholeFile("img.png", "BINARY"),
                new UnmappedRegion(OLD, "BASE", 1, 1, "NO_ARTIFACT_SPAN", null),
                new UnmappedRegion(OLD, "BASE", 9, 9, "NO_ARTIFACT_SPAN", null),
                wholeFile(R_PATH, "STALE_FILE"));
        assertThat(List.of(result.changedFiles(), result.mappedFiles(), result.unmappedFiles()))
                .containsExactly(6, 3, 3);
        assertThat(summary.mappedFiles() + summary.unmappedFiles()).isEqualTo(summary.changedFiles());
        assertThat(summary.seedCount()).isEqualTo(2);
        assertThat(summary.unmappedByReason()).containsExactly(Map.entry("BINARY", 1),
                Map.entry("NOT_INDEXED", 1), Map.entry("NO_ARTIFACT_SPAN", 2), Map.entry("STALE_FILE", 1));
    }

    @Test
    void lineCountCountsAFinalLineWithoutANewline() {
        assertThat(DiffSeeds.lineCount(null)).isZero();
        assertThat(DiffSeeds.lineCount(new byte[0])).isZero();
        assertThat(DiffSeeds.lineCount(bytes("a"))).isEqualTo(1);
        assertThat(DiffSeeds.lineCount(bytes("a\n"))).isEqualTo(1);
        assertThat(DiffSeeds.lineCount(bytes("a\nb"))).isEqualTo(2);
        assertThat(DiffSeeds.lineCount(bytes("\n\n"))).isEqualTo(2);
    }

    @Test
    void exactlyOneHundredRegionsAreListedUncut() {
        List<UnmappedRegion> hundred = regions(100);

        DiffSummary summary = DiffSeeds.summarize(result(Map.of(), hundred), "b1", "h1", 0, List.of(), false);

        assertThat(summary.unmapped()).containsExactlyElementsOf(hundred);
        assertThat(summary.unmappedTotal()).isEqualTo(100);
        assertThat(summary.unmappedByReason()).containsExactly(Map.entry("NOT_INDEXED", 100));
    }

    @Test
    void theHundredAndFirstRegionIsCutYetStillCountedInTheTotalAndHistogram() {
        List<UnmappedRegion> regions = new ArrayList<>(regions(100));
        regions.add(wholeFile("z/last.bin", "TOO_LARGE"));

        DiffSummary summary = DiffSeeds.summarize(result(Map.of(), regions), "b1", "h1", 0, List.of(), false);

        assertThat(summary.unmapped()).containsExactlyElementsOf(regions.subList(0, 100));
        assertThat(summary.unmapped()).extracting(UnmappedRegion::reason).doesNotContain("TOO_LARGE");
        assertThat(summary.unmappedTotal()).isEqualTo(101);
        assertThat(summary.unmappedByReason()).containsExactly(Map.entry("NOT_INDEXED", 100),
                Map.entry("TOO_LARGE", 1));
    }

    @Test
    void theSummaryCarriesTheCommitsUntrackedFilesAndDistinctSeedCount() {
        Map<String, List<SeedRange>> seeds = new TreeMap<>(Map.of("x:A", List.of(seed("src/A.java", 1),
                seed("src/A.java", 9)), "x:B", List.of(seed("src/B.java", 2))));

        DiffSummary summary = DiffSeeds.summarize(new DiffSeeds.Result(seeds, List.of(), 2, 2, 0), "b1", "WORKTREE",
                2, List.of("notes.txt", "tmp/a.java"), false);

        assertThat(summary).isEqualTo(new DiffSummary("b1", "WORKTREE", 2, 2, 0, 2,
                List.of("notes.txt", "tmp/a.java"), 2, List.of(), 0, Map.of(), null));
    }

    @Test
    void topFilesRankByDistinctSeededArtifactsThenPath() {
        Map<String, List<SeedRange>> seeds = new TreeMap<>();
        seeds.put("x:A1", List.of(seed("src/D.java", 1), seed("src/D.java", 5)));
        seeds.put("x:A2", List.of(seed("src/D.java", 9)));
        seeds.put("x:A3", List.of(seed("src/D.java", 12), seed("src/B.java", 3)));
        seeds.put("x:A4", List.of(seed("src/D.java", 20)));
        seeds.put("x:A5", List.of(seed("src/B.java", 7)));
        seeds.put("x:A6", List.of(seed("src/C.java", 1)));
        seeds.put("x:A7", List.of(seed("src/A.java", 1)));
        seeds.put("x:A8", List.of(seed("src/A.java", 4)));

        DiffSummary summary = DiffSeeds.summarize(result(seeds, List.of()), "b1", "h1", 0, List.of(), true);

        assertThat(summary.seedCount()).isEqualTo(8);
        assertThat(summary.topFiles()).containsExactly(new FileSeedCount("src/D.java", 4),
                new FileSeedCount("src/A.java", 2), new FileSeedCount("src/B.java", 2),
                new FileSeedCount("src/C.java", 1));
    }

    @Test
    void topFilesStopAtTwentyKeepingThePathOrderAmongEqualCounts() {
        Map<String, List<SeedRange>> seeds = new TreeMap<>();
        IntStream.range(0, 25).forEach(i -> seeds.put(String.format("x:S%02d", i),
                List.of(seed(String.format("src/F%02d.java", 24 - i), 1))));

        DiffSummary summary = DiffSeeds.summarize(result(seeds, List.of()), "b1", "h1", 0, List.of(), true);

        assertThat(summary.topFiles()).hasSize(20);
        assertThat(summary.topFiles()).extracting(FileSeedCount::path).containsExactlyElementsOf(
                IntStream.range(0, 20).mapToObj(i -> String.format("src/F%02d.java", i)).toList());
        assertThat(summary.topFiles()).extracting(FileSeedCount::seeds).containsOnly(1);
    }

    @Test
    void aRefusalWithNoSeedsServesNoTopFiles() {
        DiffSummary summary = DiffSeeds.summarize(result(Map.of(), regions(1)), "b1", "h1", 0, List.of(), true);

        assertThat(summary.topFiles()).isNull();
        assertThat(summary.seedCount()).isZero();
    }

    @Test
    void capKeepsTheFirstFiveRangesInOrderAndStatesTheTotalOnlyWhenItCuts() {
        List<SeedRange> seven = IntStream.rangeClosed(1, 7).mapToObj(i -> seed(PATH, i * 3)).toList();

        assertThat(DiffSeeds.cap(List.of())).isEqualTo(new DiffSeeds.Capped(List.of(), null));
        assertThat(DiffSeeds.cap(seven)).isEqualTo(new DiffSeeds.Capped(List.of(seed(PATH, 3), seed(PATH, 6),
                seed(PATH, 9), seed(PATH, 12), seed(PATH, 15)), 7));
    }

    @Test
    void capCopiesSoALaterChangeToTheSourceListIsNotServed() {
        List<SeedRange> source = new ArrayList<>(List.of(seed(PATH, 1), seed(PATH, 4)));

        DiffSeeds.Capped capped = DiffSeeds.cap(source);
        source.add(seed(PATH, 8));

        assertThat(capped.ranges()).containsExactly(seed(PATH, 1), seed(PATH, 4));
        assertThat(capped.total()).isNull();
    }

    private static DiffSeeds.Result compute(FileDiff file, FileContent content, Map<String, String> hashes) {
        Map<FileDiff, FileContent> contents = new HashMap<>();
        if (content != null) {
            contents.put(file, content);
        }
        return DiffSeeds.compute(List.of(file), contents, hashes::get, spans(), id -> false);
    }

    private static DiffSeeds.Result result(Map<String, List<SeedRange>> seeds, List<UnmappedRegion> unmapped) {
        return new DiffSeeds.Result(seeds, unmapped, unmapped.size(), 0, unmapped.size());
    }

    private static List<UnmappedRegion> regions(int count) {
        return IntStream.range(0, count).mapToObj(i -> wholeFile(String.format("gen/F%03d.txt", i), "NOT_INDEXED"))
                .toList();
    }

    private static ArtifactSpanIndex spans() {
        return ArtifactSpanIndex.build(DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withEvidence(M, "java.method", PATH, 2, 8),
                DiffTestGraphs.withEvidence(OLD_M, "java.method", OLD, 2, 8),
                DiffTestGraphs.withEvidence("java.method:p.R#r()", "java.method", R_PATH, 1, 9)), List.of()));
    }

    private static SeedRange seed(String path, int line) {
        return new SeedRange(path, "HEAD", line, line);
    }

    private static UnmappedRegion wholeFile(String path, String reason) {
        return new UnmappedRegion(path, null, null, null, reason, null);
    }

    private static String hash(byte[] bytes) {
        return FileFactCache.contentHash(bytes);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] lines(int count, String word) {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            text.append(word).append(' ').append(i).append('\n');
        }
        return bytes(text.toString());
    }
}
