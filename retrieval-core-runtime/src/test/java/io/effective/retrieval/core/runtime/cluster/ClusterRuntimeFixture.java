package io.effective.retrieval.core.runtime.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/** Real file extraction, graph projection, WCC, Lucene and manifest publication for recovery tests. */
final class ClusterRuntimeFixture implements AutoCloseable {
    static final String PLUGIN = "cluster-recovery-fixture";
    static final String SOURCE = "graph.node";
    static final String FIRST = "java.class:Billing";
    static final List<String> P1_MEMBERS = List.of("java.class:Billing", "java.class:Orders", "java.class:Stock");
    static final List<String> P2_MEMBERS = List.of("java.class:Billing", "java.class:Dispatch",
            "java.class:Orders", "java.class:Stock");
    final Path root;
    final LuceneArtifactSearch lucene = new LuceneArtifactSearch();
    final GraphSnapshotStore graphs = new GraphSnapshotStore();
    final IndexingManifestStore manifests = new IndexingManifestStore();
    final IndexingCoordinator coordinator;
    final RetrievalService service;
    private final ObjectMapper mapper = new ObjectMapper();
    private String projection = "P1";
    private int revision;

    ClusterRuntimeFixture(Path root, boolean enabled) throws IOException {
        this(root, enabled, true);
    }

    ClusterRuntimeFixture(Path root, boolean enabled, boolean installClusterStep) throws IOException {
        this.root = root;
        Files.createDirectories(root);
        configure(enabled);
        edit("P1");
        coordinator = new IndexingCoordinator(lucene, graphs, manifests, List.of(plugin()));
        if (installClusterStep) {
            coordinator.setClusterStep(new DefaultClusterIndexingStep(
                    new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                            Map.of("java.class", PLUGIN)), ClusteringConfig.defaults().withAlgorithm("wcc")));
        }
        service = new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphs, manifests, root);
    }

    void configure(boolean enabled) throws IOException {
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: " + enabled + "\n    algorithm: wcc\n");
    }

    void edit(String nextProjection) throws IOException {
        projection = nextProjection;
        Files.writeString(root.resolve(SOURCE), projection + "\n# revision " + (++revision) + "\n");
    }

    void neutralEdit() throws IOException {
        edit(projection);
    }

    IndexingManifest index() {
        return coordinator.index(root);
    }

    IndexingManifest forcedIndex() {
        return coordinator.index(root, true);
    }

    Path workspace() {
        return IndexingCoordinator.workspacePath(root);
    }

    Path stateDirectory() {
        return workspace().resolve("cluster-state");
    }

    Path controlPath() {
        return stateDirectory().resolve("control.json");
    }

    ClusterStateStore.LoadOutcome state() {
        return new ClusterPersistence().loadDetailed(workspace());
    }

    JsonNode control() throws IOException {
        return mapper.readTree(controlPath().toFile());
    }

    Path currentSlot() throws IOException {
        return stateDirectory().resolve("slot-" + control().path("current").path("slot").asInt() + ".json");
    }

    /** Directory obstruction works consistently even when the test process can bypass file modes. */
    Path obstruct(String relativePath) throws IOException {
        Path obstruction = workspace().resolve(relativePath);
        if (Files.isRegularFile(obstruction, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(obstruction);
        }
        Files.createDirectories(obstruction);
        Files.writeString(obstruction.resolve("blocker"), "intentional test obstruction");
        return obstruction;
    }

    void removeObstruction(Path obstruction) throws IOException {
        Files.delete(obstruction.resolve("blocker"));
        Files.delete(obstruction);
    }

    Map<String, String> ownedBytes() throws IOException {
        Map<String, String> result = new TreeMap<>();
        for (String name : List.of("cluster-state", "cluster-snapshot.json", "cluster-lineage.json")) {
            Path owned = workspace().resolve(name);
            if (!Files.exists(owned, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (var paths = Files.walk(owned)) {
                for (Path path : paths.toList()) {
                    String relative = workspace().relativize(path).toString();
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                        result.put(relative + "/", "directory");
                    } else {
                        result.put(relative, Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
                    }
                }
            }
        }
        return result;
    }

    void assertPublished(IndexingManifest result) {
        var persisted = manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(persisted.generationId()).isEqualTo(result.generationId());
        assertThat(persisted.diagnostics()).isEqualTo(result.diagnostics());
        assertThat(lucene.currentGenerationId()).contains(result.generationId());
        var graph = graphs.load(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(graph.graphGenerationId()).isEqualTo(result.generationId());
        assertThat(graph.artifactGenerationId()).isEqualTo(result.generationId());
        assertThat(GenerationPublication.inspect(root).incomplete()).isFalse();
        assertThat(GenerationPublication.inspect(root).generation()).isEqualTo(result.generationId());
        assertThat(service.status().artifactGenerationId()).isEqualTo(result.generationId());
    }

    void assertNextRunIsNoop(IndexingManifest expected) throws IOException {
        Map<String, String> bytes = ownedBytes();
        var unchanged = index();
        assertThat(unchanged.generationId()).as("repair converges to the ordinary unchanged-tree NOOP")
                .isEqualTo(expected.generationId());
        assertThat(ownedBytes()).isEqualTo(bytes);
        assertThat(GenerationPublication.inspect(root).incomplete()).isFalse();
    }

    static Diagnostic warning(IndexingManifest result, String code) {
        List<Diagnostic> matches = result.diagnostics().stream().filter(d -> d.code().equals(code)).toList();
        assertThat(matches).as(code).hasSize(1);
        Diagnostic diagnostic = matches.getFirst();
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.generationId()).isEqualTo(result.generationId());
        assertThat(diagnostic.recommendedAction()).isNotBlank();
        return diagnostic;
    }

    static void assertIncremental(IndexingManifest result) {
        assertThat(result.diagnostics()).anyMatch(d -> d.code().equals("index.incremental_reindex"));
        assertThat(result.diagnostics()).noneMatch(d -> d.code().equals("index.incremental_fallback"));
    }

    static void assertNotSkipped(IndexingManifest result) {
        assertThat(result.diagnostics()).noneMatch(d -> Boolean.TRUE.equals(d.details().get("clusteringSkipped")));
    }

    static List<String> members(ClusterStateStore.LoadOutcome state) {
        return state.snapshot().clusters().stream().flatMap(cluster -> cluster.memberArtifactIds().stream())
                .distinct().sorted().toList();
    }

    private RetrievalPlugin plugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PLUGIN, "1", List.of(), List.of(), List.of("java.class"),
                        List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((project, context) -> {
                    if (!context.accepts(SOURCE)) {
                        return List.of();
                    }
                    try {
                        List<String> ids = Files.readString(project.resolve(SOURCE)).startsWith("P2\n")
                                ? P2_MEMBERS : P1_MEMBERS;
                        return ids.stream().map(ClusterRuntimeFixture::artifact).toList();
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    List<String> ids = context.artifacts().stream().map(Artifact::id).sorted().toList();
                    List<Link> links = new ArrayList<>();
                    for (int i = 1; i < ids.size(); i++) {
                        String source = ids.get(i - 1);
                        String target = ids.get(i);
                        links.add(new Link("call:" + source + ":" + target, source, target, "calls",
                                Confidence.EXACT, "fixture call", Map.of(), PLUGIN, "fixture-generation",
                                List.of(evidence())));
                    }
                    return links;
                });
            }
        };
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.class", "shop", name, "shop." + name,
                "Service " + name, "", SOURCE + ":1", Map.of(), PLUGIN, "fixture-generation",
                List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence(PLUGIN, SOURCE, 1, 1, "fixture", "fixture graph", Confidence.EXACT);
    }

    @Override
    public void close() {
        service.release();
    }
}
