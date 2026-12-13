package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T075–T077, plan Phase F2) — every heap mechanism also runs on the incremental path,
 * which the corpus measurement (a {@code --force} full rebuild) never exercises.
 *
 * <p><b>The oracle is a full rebuild WITH THE SAME SETTINGS</b>, not an unconfigured one. A size cap
 * legitimately changes the graph relative to an uncapped run — that is the point of the cap — so
 * comparing against an uncapped rebuild would fail for the wrong reason and teach nothing. What must
 * hold is feature 163's contract: an incremental update produces the same link set as a full re-link
 * under identical configuration.
 *
 * <p><b>Why this matters more than it looks.</b> Feature 332 measured an incremental re-index
 * silently discarding <em>every</em> {@code calls} edge, permanently: the fact cache is rebuilt from
 * the lossy emission, so the damage outlives the run that caused it. A bounded parse cache, a
 * mid-run state release and a needle skip are all changes to what an extractor sees, which is
 * exactly the surface that defect lived on.
 */
class HeapFloorIncrementalParityTest {

    private static final String PROFILE = """
            pluginSettings:
              java-parse:
                parseCacheMaxEntries: 1
                parseUncacheMinBytes: 65536
                parseMaxFileBytes: 131072
            """;

    @Test
    void anIncrementalUpdateMatchesASameSettingsFullRebuild(@TempDir Path incremental, @TempDir Path full)
            throws IOException {
        seed(incremental);
        index(incremental);
        edit(incremental);
        var secondRun = indexReporting(incremental);

        assertThat(secondRun.diagnostics())
                .as("the second run must actually be INCREMENTAL. A silent full-rebuild fallback "
                        + "would make every assertion below compare a full rebuild to a full rebuild "
                        + "and pass no matter what the incremental path does.")
                .noneMatch(d -> "index.incremental_fallback".equals(d.code()));

        seed(full);
        edit(full);
        index(full);

        GraphSnapshot incrementalGraph = load(incremental);
        GraphSnapshot fullGraph = load(full);

        assertThat(ids(incrementalGraph))
                .as("artifact ids after an incremental update, against a full rebuild with the same "
                        + "settings — a cache bound of one unit forces eviction and re-parse on every "
                        + "lookup, which must change cost and nothing else")
                .containsExactlyInAnyOrderElementsOf(ids(fullGraph));
        assertThat(linkIds(incrementalGraph))
                .as("and the LINK set, which is feature 163's identical-link-set contract and the "
                        + "surface feature 332 measured being silently emptied")
                .containsExactlyInAnyOrderElementsOf(linkIds(fullGraph));
    }

    @Test
    void aRefusedFileDoesNotChangeWhatTheIncrementalPathReExtracts(@TempDir Path incremental,
            @TempDir Path full) throws IOException {
        seed(incremental);
        oversized(incremental);
        index(incremental);
        edit(incremental);
        index(incremental);

        seed(full);
        oversized(full);
        edit(full);
        index(full);

        assertThat(ids(load(incremental)))
                .as("a file the indexer refuses for size is refused identically on both paths; it "
                        + "must not become a file the incremental path treats as changed, nor one it "
                        + "quietly keeps stale artifacts for")
                .containsExactlyInAnyOrderElementsOf(ids(load(full)));
    }

    @Test
    void aNeedledExtractorBehavesTheSameOnBothPaths(@TempDir Path incremental, @TempDir Path full)
            throws IOException {
        seed(incremental);
        scheduled(incremental);
        index(incremental);
        // Touch the scheduled file so the incremental path must re-extract it through the needle.
        Files.writeString(incremental.resolve("src/main/java/app/Jobs.java"),
                scheduledSource("0 0 4 * * *"));
        index(incremental);

        seed(full);
        Files.createDirectories(full.resolve("src/main/java/app"));
        Files.writeString(full.resolve("src/main/java/app/Jobs.java"), scheduledSource("0 0 4 * * *"));
        index(full);

        assertThat(ids(load(incremental)))
                .as("the byte scan runs on the incremental path too; it must skip and admit the same "
                        + "files there as in a full rebuild")
                .containsExactlyInAnyOrderElementsOf(ids(load(full)));
    }

    private static List<String> ids(GraphSnapshot snapshot) {
        return StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .map(Artifact::id).sorted().toList();
    }

    private static List<String> linkIds(GraphSnapshot snapshot) {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .map(Link::id).sorted().toList();
    }

    private static GraphSnapshot load(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    /**
     * Indexes and returns the run's manifest, so a caller can prove the run was actually incremental.
     * Without that check every assertion here would be trivially satisfied by a silent full-rebuild
     * fallback comparing a full rebuild to a full rebuild.
     */
    private static io.effective.retrieval.core.runtime.index.IndexingManifest indexReporting(Path root) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(root));
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(),
                plugins).index(root);
    }

    /**
     * Feature 379 (US4, diff gate): the refusal receipt's SCOPE on incremental and NOOP runs, pinned
     * rather than assumed. An incremental run hands java-source only the changed files, so the
     * aggregate counts the refusals THIS run's parse calls observed, which can be fewer than the files
     * the index leaves out. Whatever that number is, it must reconcile with the per-file receipts in
     * the same manifest, there must be exactly one aggregate, and a NOOP run republishes the prior
     * manifest with exactly one aggregate, never two.
     */
    @Test
    void theRefusalReceiptReconcilesWithItsOwnRunOnIncrementalAndNoopRuns(@TempDir Path root)
            throws IOException {
        seed(root);
        oversized(root);
        var first = indexReporting(root);
        assertThat(summaries(first)).as("a full run carries one aggregate").hasSize(1);
        assertThat(refusedCount(first)).as("and it counts the oversized file").isEqualTo(1L);

        edit(root);
        var incremental = indexReporting(root);
        assertThat(incremental.diagnostics())
                .as("the second run must be INCREMENTAL, or this proves nothing about that path")
                .noneMatch(d -> "index.incremental_fallback".equals(d.code()));
        assertThat(summaries(incremental)).as("one aggregate on the incremental run").hasSize(1);
        assertThat(refusedCount(incremental))
                .as("the aggregate reconciles with the per-file receipts of ITS OWN run")
                .isEqualTo(perFileCount(incremental));

        var noop = indexReporting(root);
        assertThat(summaries(noop)).as("a NOOP run republishes exactly one aggregate").hasSize(1);
        assertThat(refusedCount(noop)).isEqualTo(perFileCount(noop));
    }

    private static List<Diagnostic> summaries(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> "java.parse.file-too-large.summary".equals(d.code())).toList();
    }

    private static long perFileCount(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> "java.parse.file-too-large".equals(d.code())).count();
    }

    private static long refusedCount(IndexingManifest manifest) {
        return ((Number) summaries(manifest).get(0).details().get("refusedCount")).longValue();
    }

    private static void index(Path root) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(root));
        new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(root);
    }

    private static void seed(Path root) throws IOException {
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>inc</artifactId><version>1</version></project>
                """);
        write(root, "retrieval-profile.yml", PROFILE);
        write(root, "src/main/java/app/A.java", """
                package app;
                public class A {
                    public void callB() {
                        new B().go();
                    }
                }
                """);
        write(root, "src/main/java/app/B.java", """
                package app;
                public class B {
                    public void go() {
                    }
                }
                """);
        write(root, "src/main/java/app/C.java", """
                package app;
                public class C {
                    public void idle() {
                    }
                }
                """);
    }

    private static void edit(Path root) throws IOException {
        write(root, "src/main/java/app/B.java", """
                package app;
                public class B {
                    public void go() {
                    }

                    public void alsoGo() {
                    }
                }
                """);
    }

    private static void oversized(Path root) throws IOException {
        write(root, "src/main/java/app/Generated.java",
                "package app;\npublic class Generated {}\n// " + "x".repeat(140_000));
    }

    private static void scheduled(Path root) throws IOException {
        write(root, "src/main/java/app/Jobs.java", scheduledSource("0 0 3 * * *"));
    }

    private static String scheduledSource(String cron) {
        return """
                package app;

                import org.springframework.scheduling.annotation.Scheduled;

                public class Jobs {
                    @Scheduled(cron = "%s")
                    public void nightly() {
                    }
                }
                """.formatted(cron);
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
