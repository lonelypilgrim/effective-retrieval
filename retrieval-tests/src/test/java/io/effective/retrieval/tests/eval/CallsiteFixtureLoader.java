package io.effective.retrieval.tests.eval;

import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 117 (082+J) — loader for the generic synthetic Java callsite ground-truth fixture under
 * {@code retrieval-tests/src/test/resources/fixtures/callsite-groundtruth/}. Mirrors
 * {@link io.effective.retrieval.tests.chain.ChainFixtureLoader}: copies the fixture into a temp dir,
 * assembles the runtime, runs one {@code index(...)} pass through the production indexer path, and
 * exposes the resulting {@link IndexingManifest} (for feature-084 diagnostics) and {@link GraphSnapshot}
 * (for {@code calls}/constructor links). This is a SECOND corpus, distinct from the chain spine fixture
 * (FR-008), and is deliberately project-agnostic (neutral {@code com.example.gt} domain).
 */
public final class CallsiteFixtureLoader {

    private static final String FIXTURE_CLASSPATH_ROOT = "fixtures/callsite-groundtruth";

    private CallsiteFixtureLoader() {
    }

    /** Result of one fixture index: the indexing manifest and the graph snapshot. */
    public record Loaded(IndexingManifest manifest, GraphSnapshot snapshot, Path projectRoot) {
    }

    public static Loaded loadInto(Path targetRoot) {
        return loadInto(targetRoot, false);
    }

    /**
     * Feature 089 — index the fixture with the OPT-IN symbol-solver lane enabled by writing a
     * {@code retrieval-profile.yml} that sets {@code pluginSettings.java-source.symbolSolver: true} (and
     * declares the fixture's Java source root so the {@code JavaParserTypeSolver} can see it). When
     * {@code symbolSolver} is false this is byte-identical to {@link #loadInto(Path)} (no profile file).
     */
    public static Loaded loadInto(Path targetRoot, boolean symbolSolver) {
        copyFixture(targetRoot);
        if (symbolSolver) {
            writeSymbolSolverProfile(targetRoot);
        }
        return indexInto(targetRoot);
    }

    private static void writeSymbolSolverProfile(Path targetRoot) {
        String yaml = "sourceRoots:\n"
                + "  java.source:\n"
                + "    - src/main/java\n"
                + "pluginSettings:\n"
                + "  java-source:\n"
                + "    symbolSolver: true\n";
        try {
            Files.writeString(targetRoot.resolve("retrieval-profile.yml"), yaml);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static Loaded indexInto(Path targetRoot) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class)
                .stream().map(ServiceLoader.Provider::get).toList();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore, plugins);
        ClusteringLinkScope registry = ClusteringLinkScope.frozen();
        coordinator.setClusterStep(new DefaultClusterIndexingStep(registry, ClusteringConfig.defaults()));

        IndexingManifest manifest = coordinator.index(targetRoot);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(targetRoot));
        return new Loaded(manifest, snapshot, targetRoot);
    }

    private static void copyFixture(Path target) {
        try {
            URL root = Thread.currentThread().getContextClassLoader().getResource(FIXTURE_CLASSPATH_ROOT);
            if (root == null) {
                throw new IllegalStateException("Callsite fixture missing on classpath at " + FIXTURE_CLASSPATH_ROOT);
            }
            Path sourceRoot = Path.of(root.toURI());
            Files.createDirectories(target);
            Files.walkFileTree(sourceRoot, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                        throws IOException {
                    Files.createDirectories(target.resolve(sourceRoot.relativize(dir).toString()));
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                        throws IOException {
                    Files.copy(file, target.resolve(sourceRoot.relativize(file).toString()));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (URISyntaxException | IOException ex) {
            throw new UncheckedIOException(new IOException("Failed to copy callsite fixture", ex));
        }
    }
}
