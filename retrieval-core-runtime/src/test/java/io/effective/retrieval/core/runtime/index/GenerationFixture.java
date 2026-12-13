package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

final class GenerationFixture implements AutoCloseable {
    static final String ALPHA = "src/Alpha.java";
    static final String BETA = "src/Beta.java";
    static final String A = "java.class:Alpha";
    static final String B = "java.class:Beta";
    static final String C = "java.class:Replacement";
    static final String LINK = "fixture:alpha:beta";
    static final String PLUGIN = "integrity-fixture";

    final Path root;
    final LuceneArtifactSearch search;
    final GraphSnapshotStore graphs;
    final IndexingManifestStore manifests;
    final IndexingCoordinator coordinator;
    final RetrievalService service;
    boolean failAlpha;
    RuntimeException abortArtifacts;
    RuntimeException abortLinks;
    EvidencePrecision precision;
    boolean normalizeSource;
    boolean projectInputs;
    boolean replacement;
    boolean emptyAlpha;
    boolean renameAlpha;
    boolean duplicateAlphaOrigin;

    GenerationFixture(Path root) throws IOException {
        this(root, new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore());
    }

    GenerationFixture(Path root, LuceneArtifactSearch search, GraphSnapshotStore graphs,
            IndexingManifestStore manifests) throws IOException {
        this.root = root;
        this.search = search;
        this.graphs = graphs;
        this.manifests = manifests;
        Files.createDirectories(root.resolve("src"));
        if (!Files.exists(root.resolve(ALPHA))) {
            editAlpha("originalAlpha");
        }
        if (!Files.exists(root.resolve(BETA))) {
            Files.writeString(root.resolve(BETA), "class Beta {}");
        }
        coordinator = new IndexingCoordinator(search, graphs, manifests, List.of(plugin()));
        service = new RetrievalService(coordinator, search, new GraphTraversalService(), graphs, manifests, root);
    }

    void editAlpha(String field) throws IOException {
        Files.writeString(root.resolve(ALPHA), "class Alpha { int " + field + "; }");
    }

    Path workspace() {
        return IndexingCoordinator.workspacePath(root);
    }

    FileFactCache.CacheContents cache() {
        return FileFactCache.load(workspace()).orElseThrow();
    }

    List<String> graphIds() {
        var snapshot = graphs.load(IndexingCoordinator.graphSnapshotPath(root));
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .map(Artifact::id).toList();
    }

    private RetrievalPlugin plugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PLUGIN, "1", List.of(), List.of(), List.of("java.class"),
                        List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(projectInputs ? IncrementalCapabilities.PROJECT_INPUTS
                                : IncrementalCapabilities.PER_FILE_SAFE), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((project, context) -> {
                    if (!context.accepts(ALPHA) || !Files.exists(root.resolve(ALPHA))) {
                        return List.of();
                    }
                    if (abortArtifacts != null) {
                        throw abortArtifacts;
                    }
                    if (failAlpha) {
                        throw new IllegalStateException("failed Alpha in the artifact phase");
                    }
                    return emptyAlpha ? List.of() : List.of(fact(A, renameAlpha ? "ZebraFactory" : "Alpha", ALPHA));
                }, (project, context) -> Stream.of(
                        duplicateAlphaOrigin && context.accepts(BETA) && Files.exists(root.resolve(BETA))
                                ? fact(A, "Alpha", BETA) : null,
                        context.accepts(BETA) && Files.exists(root.resolve(BETA))
                                ? fact(B, "Beta", BETA) : null,
                        context.accepts(ALPHA) && replacement ? fact(C, "Replacement", ALPHA) : null)
                        .filter(java.util.Objects::nonNull).toList());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    if (abortLinks != null) {
                        throw abortLinks;
                    }
                    return context.artifacts().stream().map(Artifact::id).toList().containsAll(List.of(A, B))
                            ? List.of(new Link(LINK, A, B, "calls", Confidence.EXACT, "fixture", Map.of(), PLUGIN,
                                    "fixture", List.of(evidence(ALPHA))))
                            : List.of();
                });
            }
        };
    }

    private Artifact fact(String id, String name, String file) {
        try {
            String source = Files.readString(root.resolve(file));
            if (normalizeSource) {
                source = source.strip();
            }
            return new Artifact(id, "java.class", "app", name, "app." + name, source, source,
                    file + ":L1-L1", Map.of(), PLUGIN, "fixture", List.of(evidence(file)));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Evidence evidence(String file) {
        return new Evidence(PLUGIN, file, 1, 1, file, "fixture", Confidence.EXACT, precision);
    }

    @Override
    public void close() {
        service.release();
    }
}
