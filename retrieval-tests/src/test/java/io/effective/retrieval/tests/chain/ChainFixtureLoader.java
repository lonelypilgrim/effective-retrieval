package io.effective.retrieval.tests.chain;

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
 * Feature 060 — loader for the synthetic chain fixture under
 * {@code retrieval-tests/src/test/resources/fixtures/chain/}. Copies the fixture tree
 * into a {@link java.nio.file.Path TempDir}, manually assembles the runtime (mirrors
 * {@code RetrievalRuntimeFactory.create(...)}), and runs one {@code indexProject(...)}
 * pass through the production indexer path (required to catch C1). Clustering is wired
 * explicitly below: feature 068 made {@code RetrievalRuntimeFactory.create(...)} wire
 * {@link DefaultClusterIndexingStep} by default, but this loader keeps its own explicit
 * wiring for test isolation (it constructs the coordinator directly, not via the factory).
 *
 * <p>Use with JUnit 5 {@code @TestInstance(PER_CLASS)} to amortize the index cost
 * across scenarios in a single test class.
 */
public final class ChainFixtureLoader {

    private static final String FIXTURE_CLASSPATH_ROOT = "fixtures/chain";

    private ChainFixtureLoader() {
    }

    /** Result of one fixture index + bind, plus the constant artifact ids the test pins. */
    public record Loaded(RetrievalService service, Path projectRoot, IndexingManifest manifest,
                         ChainConstants constants) {
    }

    /**
     * Copy the chain fixture to {@code targetRoot}, build a fresh service wired with
     * all ServiceLoader plugins plus clustering, run {@code indexProject}, and resolve
     * the canonical artifact-id constants by introspecting the resulting graph.
     */
    public static Loaded loadInto(Path targetRoot) {
        copyFixture(targetRoot);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class)
                .stream().map(ServiceLoader.Provider::get).toList();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore, plugins);

        // Round 4 F2: wire clustering explicitly. Feature 068 made RetrievalRuntimeFactory
        // wire DefaultClusterIndexingStep by default, but this loader builds the coordinator
        // directly (not via the factory), so it keeps its own explicit wiring for test isolation.
        ClusteringLinkScope registry = ClusteringLinkScope.frozen();
        coordinator.setClusterStep(new DefaultClusterIndexingStep(registry, ClusteringConfig.defaults()));

        IndexingManifest manifest = coordinator.index(targetRoot);

        ArtifactStructureService structureService = new ArtifactStructureService(
                StructureProviderRegistry.fromServiceLoader());
        ClusterRetrievalService clusterRetrievalService = new ClusterRetrievalService();
        RetrievalService service = new RetrievalService(coordinator, search, new GraphTraversalService(),
                graphStore, manifestStore, targetRoot)
                .withStructureService(structureService)
                .withClusterRetrievalService(clusterRetrievalService);

        // Reload Lucene + graph snapshot so query surfaces are wired through the
        // production read path (parity with how production CLI / MCP cold-start).
        service.loadStoredIndex(targetRoot);

        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(targetRoot));
        ChainConstants constants = ChainConstants.derive(snapshot);
        return new Loaded(service, targetRoot, manifest, constants);
    }

    private static void copyFixture(Path target) {
        try {
            URL root = Thread.currentThread().getContextClassLoader().getResource(FIXTURE_CLASSPATH_ROOT);
            if (root == null) {
                throw new IllegalStateException("Chain fixture missing on classpath at " + FIXTURE_CLASSPATH_ROOT);
            }
            Path sourceRoot = Path.of(root.toURI());
            Files.createDirectories(target);
            Files.walkFileTree(sourceRoot, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                        throws IOException {
                    Path rel = sourceRoot.relativize(dir);
                    Files.createDirectories(target.resolve(rel.toString()));
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                        throws IOException {
                    Path rel = sourceRoot.relativize(file);
                    Files.copy(file, target.resolve(rel.toString()));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (URISyntaxException | IOException ex) {
            throw new UncheckedIOException(new IOException("Failed to copy chain fixture", ex));
        }
    }

    /**
     * Stable artifact-id constants for the canonical chain. Derived from the actual
     * indexed snapshot (NOT guessed) so a single id-format change in any plugin
     * fails fast at loader construction rather than mid-test.
     */
    public record ChainConstants(
            String strutsActionWorkspace,
            String beanWorkspaceAction,
            String beanDocumentService,
            String beanDocumentDao,
            String javaClassWorkspaceAction,
            String javaClassDocumentService,
            String javaClassDocumentDao,
            String stmtGetDocuments,
            String stmtMarkRead,
            String tableDocument,
            String templateWorkspace,
            String securityRuleWorkspace
    ) {
        static ChainConstants derive(GraphSnapshot snapshot) {
            return new ChainConstants(
                    findSingleByKind(snapshot, "struts.action"),
                    findSingleByKindAndName(snapshot, "spring.bean", "workspaceAction"),
                    findSingleByKindAndName(snapshot, "spring.bean", "documentService"),
                    findSingleByKindAndName(snapshot, "spring.bean", "documentDao"),
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.chain.WorkspaceAction"),
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.chain.DocumentService"),
                    findSingleByKindAndQualified(snapshot, "java.class", "com.example.chain.DocumentDao"),
                    findSingleByKindAndId(snapshot, "mybatis.statement", "getDocuments"),
                    findSingleByKindAndId(snapshot, "mybatis.statement", "markRead"),
                    findSingleByKind(snapshot, "db.table"),
                    findSingleByKind(snapshot, "ftl.template"),
                    findSingleByKind(snapshot, "security.rule"));
        }

        public List<String> all() {
            return List.of(strutsActionWorkspace, beanWorkspaceAction, beanDocumentService, beanDocumentDao,
                    javaClassWorkspaceAction, javaClassDocumentService, javaClassDocumentDao,
                    stmtGetDocuments, stmtMarkRead, tableDocument, templateWorkspace, securityRuleWorkspace);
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
            throw new IllegalStateException("Expected exactly one " + kind + " artifact in the chain fixture; "
                    + "got " + hits.size() + " ids=" + hits.stream().map(Artifact::id).toList());
        }
        return hits.get(0).id();
    }

    private static String findSingleByKindAndName(GraphSnapshot snapshot, String kind, String name) {
        Optional<Artifact> hit = artifactsByKind(snapshot, kind).stream()
                .filter(a -> name.equals(a.name())).findFirst();
        return hit.orElseThrow(() -> new IllegalStateException(
                "Chain fixture missing " + kind + " named '" + name + "'")).id();
    }

    private static String findSingleByKindAndQualified(GraphSnapshot snapshot, String kind, String qualifiedName) {
        Optional<Artifact> hit = artifactsByKind(snapshot, kind).stream()
                .filter(a -> qualifiedName.equals(a.qualifiedName())).findFirst();
        return hit.orElseThrow(() -> new IllegalStateException(
                "Chain fixture missing " + kind + " with qualifiedName '" + qualifiedName + "'")).id();
    }

    private static String findSingleByKindAndId(GraphSnapshot snapshot, String kind, String idSuffix) {
        Optional<Artifact> hit = artifactsByKind(snapshot, kind).stream()
                .filter(a -> a.id().endsWith("." + idSuffix)).findFirst();
        return hit.orElseThrow(() -> new IllegalStateException(
                "Chain fixture missing " + kind + " ending with '." + idSuffix + "'")).id();
    }
}
