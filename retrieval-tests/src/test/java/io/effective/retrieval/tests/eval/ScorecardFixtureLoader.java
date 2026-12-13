package io.effective.retrieval.tests.eval;

import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.cluster.ClusterRetrievalService;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.stream.StreamSupport;

/**
 * Feature 121 — loader for the committed scorecard release-gate fixture under
 * {@code retrieval-tests/src/test/resources/fixtures/scorecard/}. Mirrors
 * {@link io.effective.retrieval.tests.chain.ChainFixtureLoader}: copies the fixture into a temp dir,
 * assembles the production runtime (real {@link IndexingCoordinator} + ServiceLoader plugins), runs one
 * {@code index(...)} pass, reloads the stored index through the production read path, and exposes a
 * {@link ScorecardConstants} record DERIVED fail-fast from the indexed snapshot (FR-008) plus the loaded
 * {@link GraphSnapshot} for per-artifact link reads.
 *
 * <p>This is a SECOND corpus distinct from the chain spine fixture; it carries real {@code calls} +
 * {@code same_method_as} coverage evidence, a member-name collision for type+member ranking, sibling
 * dotted config keys, and a typed {@code db.table} — none of which the chain fixture has.
 */
public final class ScorecardFixtureLoader {

    private static final String FIXTURE_CLASSPATH_ROOT = "fixtures/scorecard";

    private ScorecardFixtureLoader() {
    }

    /** Result of one fixture index + bind: service, snapshot, manifest, derived constants. */
    public record Loaded(RetrievalService service, GraphSnapshot snapshot, IndexingManifest manifest,
                         Path projectRoot, ScorecardConstants constants) {
    }

    public static Loaded loadInto(Path targetRoot) {
        copyFixture(targetRoot);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class)
                .stream().map(ServiceLoader.Provider::get).toList();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore, plugins);

        // Wire clustering explicitly for test isolation (loader builds the coordinator directly,
        // not via RetrievalRuntimeFactory) — mirrors ChainFixtureLoader. Clustering is opt-in and the
        // fixture profile leaves it off; the step is a no-op there but keeps parity with production wiring.
        ClusteringLinkScope registry = ClusteringLinkScope.frozen();
        coordinator.setClusterStep(new DefaultClusterIndexingStep(registry, ClusteringConfig.defaults()));

        IndexingManifest manifest = coordinator.index(targetRoot);

        ArtifactStructureService structureService = new ArtifactStructureService(
                StructureProviderRegistry.fromServiceLoader());
        ClusterRetrievalService clusterRetrievalService = new ClusterRetrievalService();
        RetrievalService service = new RetrievalService(coordinator, search, new GraphTraversalService(),
                graphStore, manifestStore, targetRoot)
                .withStructureService(structureService)
                .withClusterRetrievalService(clusterRetrievalService)
                // Feature 339: production builds this service through RetrievalRuntimeFactory, which
                // injects the edge-type registry. This fixture constructs it directly, so without the
                // same injection the captured packets omit the completeness block's posture — i.e. the
                // golden would advertise a shape production does not emit, which is the inverse of the
                // RC-005 defect this feature exists to prevent.
                .withEdgeTypeRegistry(io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry.build(
                        plugins.stream().map(
                                io.effective.retrieval.core.api.plugin.RetrievalPlugin::descriptor).toList(),
                        new io.effective.retrieval.core.runtime.schema.SchemaRegistry()));

        // Reload Lucene + graph snapshot so query surfaces are wired through the production read path
        // (parity with how production CLI / MCP cold-start).
        service.loadStoredIndex(targetRoot);

        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(targetRoot));
        ScorecardConstants constants = ScorecardConstants.derive(snapshot);
        return new Loaded(service, snapshot, manifest, targetRoot, constants);
    }

    private static void copyFixture(Path target) {
        try {
            URL root = Thread.currentThread().getContextClassLoader().getResource(FIXTURE_CLASSPATH_ROOT);
            if (root == null) {
                throw new IllegalStateException("Scorecard fixture missing on classpath at " + FIXTURE_CLASSPATH_ROOT);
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
            throw new UncheckedIOException(new IOException("Failed to copy scorecard fixture", ex));
        }
    }

    /**
     * Stable artifact-id constants for the scorecard fixture, DERIVED from the actual indexed snapshot
     * (NOT guessed) so a single id-format change in any plugin fails fast at loader construction rather
     * than as a silent miss mid-probe (FR-008). Each finder throws on missing/ambiguous — the loader's
     * assertion-of-correctness (T002), exercised negatively by T013.
     */
    public record ScorecardConstants(
            String fooServiceClass,
            String fooLoadFoo,
            String fooUnusedThing,
            String barServiceClass,
            String barLoadFoo,
            String paymentCharge,
            String widgetServiceClass,
            String fooServiceTest,
            String fooServiceTestSibling,
            String barServiceTest,
            String widgetServiceTest,
            String invoiceTable
    ) {
        static ScorecardConstants derive(GraphSnapshot snapshot) {
            return new ScorecardConstants(
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.scorecard.FooService"),
                    findSingleByKindAndIdSuffix(snapshot, "java.method", "com.example.scorecard.FooService#loadFoo()"),
                    findSingleByKindAndIdSuffix(snapshot, "java.method", "com.example.scorecard.FooService#unusedThing()"),
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.scorecard.BarService"),
                    findSingleByKindAndIdSuffix(snapshot, "java.method", "com.example.scorecard.BarService#loadFoo()"),
                    findSingleByKindAndIdSuffix(snapshot, "java.method", "com.example.scorecard.PaymentService#charge()"),
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.scorecard.WidgetService"),
                    findSingleByKindAndIdSuffix(snapshot, "test.junit.method",
                            "com.example.scorecard.FooServiceTest#shouldLoadFoo"),
                    findSingleByKindAndIdSuffix(snapshot, "java.method",
                            "com.example.scorecard.FooServiceTest#shouldLoadFoo()"),
                    findSingleByKindAndIdSuffix(snapshot, "test.junit.method",
                            "com.example.scorecard.BarServiceTest#shouldChargeAndName"),
                    findSingleByKindAndIdSuffix(snapshot, "test.junit.method",
                            "com.example.scorecard.WidgetServiceTest#shouldRenderWidget"),
                    findSingleByKind(snapshot, "db.table"));
        }
    }

    private static List<Artifact> artifactsByKind(GraphSnapshot snapshot, String kind) {
        List<Artifact> hits = new ArrayList<>();
        StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> kind.equals(a.kind()))
                .forEach(hits::add);
        return hits;
    }

    private static String findSingleByKind(GraphSnapshot snapshot, String kind) {
        List<Artifact> hits = artifactsByKind(snapshot, kind);
        if (hits.size() != 1) {
            throw new IllegalStateException("Expected exactly one " + kind + " artifact in the scorecard fixture; "
                    + "got " + hits.size() + " ids=" + hits.stream().map(Artifact::id).toList());
        }
        return hits.get(0).id();
    }

    private static String findSingleByKindAndQualified(GraphSnapshot snapshot, String kind, String qualifiedName) {
        List<Artifact> hits = artifactsByKind(snapshot, kind).stream()
                .filter(a -> qualifiedName.equals(a.qualifiedName())).toList();
        if (hits.size() != 1) {
            throw new IllegalStateException("Scorecard fixture: expected exactly one " + kind
                    + " with qualifiedName '" + qualifiedName + "'; got " + hits.size()
                    + " ids=" + hits.stream().map(Artifact::id).toList());
        }
        return hits.get(0).id();
    }

    private static String findSingleByKindAndIdSuffix(GraphSnapshot snapshot, String kind, String idSuffix) {
        List<Artifact> hits = artifactsByKind(snapshot, kind).stream()
                .filter(a -> a.id().endsWith(":" + idSuffix) || a.id().endsWith("." + idSuffix)
                        || a.id().endsWith(idSuffix)).toList();
        Optional<Artifact> exact = hits.stream().filter(a -> a.id().endsWith(idSuffix)).findFirst();
        if (exact.isEmpty()) {
            throw new IllegalStateException("Scorecard fixture: missing " + kind
                    + " whose id ends with '" + idSuffix + "'");
        }
        // Guard ambiguity: more than one artifact of this kind ending with the suffix is a drift signal.
        long matches = hits.stream().filter(a -> a.id().endsWith(idSuffix)).count();
        if (matches != 1) {
            throw new IllegalStateException("Scorecard fixture: ambiguous " + kind + " for id suffix '"
                    + idSuffix + "'; matched " + matches);
        }
        return exact.get().id();
    }
}
