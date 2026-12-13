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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Feature 531 (T010 side decision, FR-013, FR-015): the side is decided by indexed content; the block is bounded. */
class DiffSeedsTest {

    private static final String PATH = "src/p/M.java";
    private static final String M = "java.method:p.M#m()";
    private static final byte[] BASE = lines(9, "base");
    private static final byte[] HEAD = lines(9, "head");
    private static final FileDiff CHANGE = new FileDiff(PATH, PATH, Kind.TEXT, List.of(new Hunk(3, 1, 4, 1)));

    @Test
    void anIndexMatchingTheHeadMapsHeadSideLines() {
        DiffSeeds.Result result = compute(CHANGE, new FileContent(BASE, HEAD, false), Map.of(PATH, hash(HEAD)));

        assertThat(result.seeds()).containsExactly(Map.entry(M, List.of(new SeedRange(PATH, "HEAD", 4, 4))));
        assertThat(result.mappedFiles()).isEqualTo(1);
    }

    @Test
    void anIndexMatchingTheBaseMapsBaseSideLines() {
        DiffSeeds.Result result = compute(CHANGE, new FileContent(BASE, HEAD, false), Map.of(PATH, hash(BASE)));

        assertThat(result.seeds()).containsExactly(Map.entry(M, List.of(new SeedRange(PATH, "BASE", 3, 3))));
    }

    @Test
    void anIndexMatchingNeitherSideIsAStaleFile() {
        DiffSeeds.Result result = compute(CHANGE, new FileContent(BASE, HEAD, false),
                Map.of(PATH, hash(lines(9, "other"))));

        assertThat(result.seeds()).isEmpty();
        assertThat(result.unmapped()).containsExactly(wholeFile(PATH, "STALE_FILE"));
        assertThat(result.unmappedFiles()).isEqualTo(1);
    }

    @Test
    void aFileTheIndexNeverSawIsNotIndexed() {
        DiffSeeds.Result result = compute(CHANGE, new FileContent(BASE, HEAD, false), Map.of());

        assertThat(result.unmapped()).containsExactly(wholeFile(PATH, "NOT_INDEXED"));
    }

    @Test
    void binaryWinsOverAnIndexedHash() {
        FileDiff binary = new FileDiff(PATH, PATH, Kind.BINARY, List.of());

        DiffSeeds.Result result = compute(binary, null, Map.of(PATH, hash(HEAD)));

        assertThat(result.unmapped()).containsExactly(wholeFile(PATH, "BINARY"));
    }

    @Test
    void submoduleAndModeOnlyFilesAreUnmappedByKind() {
        Map<FileDiff, FileContent> contents = new HashMap<>();
        DiffSeeds.Result result = DiffSeeds.compute(List.of(new FileDiff("lib", "lib", Kind.SUBMODULE, List.of()),
                new FileDiff("run.sh", "run.sh", Kind.MODE_ONLY, List.of())), contents, p -> null, spans(), id -> false);

        assertThat(result.unmapped()).containsExactly(wholeFile("lib", "SUBMODULE"), wholeFile("run.sh", "MODE_ONLY"));
        assertThat(result.changedFiles()).isEqualTo(2);
    }

    @Test
    void aTooLargeFileIsUnmappedWithoutContent() {
        DiffSeeds.Result result = compute(CHANGE, new FileContent(null, null, true), Map.of(PATH, hash(HEAD)));

        assertThat(result.unmapped()).containsExactly(wholeFile(PATH, "TOO_LARGE"));
    }

    @Test
    void aRenameLooksUpTheHeadPathAndTheBasePath() {
        FileDiff rename = new FileDiff("src/p/Old.java", PATH, Kind.TEXT, List.of(new Hunk(3, 1, 4, 1)));

        DiffSeeds.Result headMatch = compute(rename, new FileContent(BASE, HEAD, false), Map.of(PATH, hash(HEAD)));
        DiffSeeds.Result baseMatch = compute(rename, new FileContent(BASE, HEAD, false),
                Map.of("src/p/Old.java", hash(BASE)));

        assertThat(headMatch.seeds()).containsExactly(Map.entry(M, List.of(new SeedRange(PATH, "HEAD", 4, 4))));
        assertThat(baseMatch.unmapped()).containsExactly(
                new UnmappedRegion("src/p/Old.java", "BASE", 3, 3, "NO_ARTIFACT_SPAN", null));
    }

    @Test
    void theUnmappedListIsCutAtOneHundredWithAnExactTotalAndHistogram() {
        List<FileDiff> files = new ArrayList<>();
        Map<FileDiff, FileContent> contents = new LinkedHashMap<>();
        IntStream.range(0, 101).forEach(i -> {
            FileDiff file = new FileDiff(String.format("gen/F%03d.txt", i), String.format("gen/F%03d.txt", i),
                    Kind.TEXT, List.of(new Hunk(1, 1, 1, 1)));
            files.add(file);
            contents.put(file, new FileContent(BASE, HEAD, false));
        });
        files.add(new FileDiff("img.png", "img.png", Kind.BINARY, List.of()));
        DiffSeeds.Result result = DiffSeeds.compute(files, contents, p -> null, spans(), id -> false);

        DiffSummary summary = DiffSeeds.summarize(result, "b1", "WORKTREE", 3, List.of("u1", "u2", "u3"), false);

        assertThat(summary.unmapped()).hasSize(100);
        assertThat(summary.unmapped().getFirst().path()).isEqualTo("gen/F000.txt");
        assertThat(summary.unmappedTotal()).isEqualTo(102);
        assertThat(summary.unmappedByReason()).containsExactly(Map.entry("BINARY", 1), Map.entry("NOT_INDEXED", 101));
        assertThat(summary.changedFiles()).isEqualTo(102);
        assertThat(summary.unmappedFiles()).isEqualTo(102);
        assertThat(summary.untrackedFiles()).isEqualTo(3);
        assertThat(summary.topFiles()).isNull();
    }

    @Test
    void topFilesAreFilledOnlyOnRefusalByDistinctSeedsThenPath() {
        FileDiff r = new FileDiff("src/p/R.java", "src/p/R.java", Kind.TEXT, List.of(new Hunk(2, 1, 2, 1)));
        Map<FileDiff, FileContent> contents = new LinkedHashMap<>();
        contents.put(CHANGE, new FileContent(BASE, HEAD, false));
        contents.put(r, new FileContent(BASE, HEAD, false));
        DiffSeeds.Result result = DiffSeeds.compute(List.of(CHANGE, r), contents,
                Map.of(PATH, hash(HEAD), "src/p/R.java", hash(HEAD))::get, spans(), id -> false);

        DiffSummary refused = DiffSeeds.summarize(result, "b1", "h1", 0, List.of(), true);

        assertThat(refused.seedCount()).isEqualTo(2);
        assertThat(refused.topFiles()).containsExactly(new FileSeedCount(PATH, 1),
                new FileSeedCount("src/p/R.java", 1));
    }

    @Test
    void seededByIsCutAtFiveWithTheTotal() {
        List<SeedRange> six = IntStream.rangeClosed(1, 6).mapToObj(i -> new SeedRange(PATH, "HEAD", i * 2, i * 2))
                .toList();

        assertThat(DiffSeeds.cap(six)).isEqualTo(new DiffSeeds.Capped(six.subList(0, 5), 6));
        assertThat(DiffSeeds.cap(six.subList(0, 5))).isEqualTo(new DiffSeeds.Capped(six.subList(0, 5), null));
    }

    @Test
    void anOriginsRangesAreServedInLineOrderWhateverOrderTheFilesArrivedIn() {
        // Defensive (FR-007): one artifact has one served location, so git's file order is already its line order;
        // two entries for one path in reverse hunk order show the ranges are sorted, not taken as listed.
        FileDiff later = new FileDiff(PATH, PATH, Kind.TEXT, List.of(new Hunk(7, 1, 7, 1)));
        FileDiff earlier = new FileDiff(PATH, PATH, Kind.TEXT, List.of(new Hunk(3, 1, 3, 1)));
        FileContent content = new FileContent(BASE, HEAD, false);
        Map<FileDiff, FileContent> contents = new HashMap<>();
        contents.put(later, content);
        contents.put(earlier, content);

        DiffSeeds.Result result = DiffSeeds.compute(List.of(later, earlier), contents, Map.of(PATH, hash(HEAD))::get,
                spans(), id -> false);

        assertThat(result.seeds()).containsExactly(Map.entry(M, List.of(new SeedRange(PATH, "HEAD", 3, 3),
                new SeedRange(PATH, "HEAD", 7, 7))));
    }

    private static DiffSeeds.Result compute(FileDiff file, FileContent content, Map<String, String> hashes) {
        Map<FileDiff, FileContent> contents = new HashMap<>();
        if (content != null) {
            contents.put(file, content);
        }
        return DiffSeeds.compute(List.of(file), contents, hashes::get, spans(), id -> false);
    }

    private static ArtifactSpanIndex spans() {
        return ArtifactSpanIndex.build(DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withEvidence(M, "java.method", PATH, 2, 8),
                DiffTestGraphs.withEvidence(M.replace("M#m", "R#r"), "java.method", "src/p/R.java", 1, 9)),
                List.of()));
    }

    private static UnmappedRegion wholeFile(String path, String reason) {
        return new UnmappedRegion(path, null, null, null, reason, null);
    }

    private static String hash(byte[] bytes) {
        return FileFactCache.contentHash(bytes);
    }

    private static byte[] lines(int count, String word) {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            text.append(word).append(' ').append(i).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }
}
