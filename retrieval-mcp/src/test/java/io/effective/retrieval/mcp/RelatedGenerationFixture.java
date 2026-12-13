package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.AssembleRelatedContextTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Shared test-jar fixture; artifact, graph and manifest generations deliberately coincide. */
public final class RelatedGenerationFixture implements AutoCloseable {
    public enum State { UNBOUND, UNINDEXED, INDEXED }
    public enum Detail { DEFAULT, SPARSE, ANNOTATED }
    public static final String GEN = "gen-433";
    public static final String ID = "java.class:com.example.OrderService";
    private final RetrievalService service;
    private final Path root;
    private final State state;

    public RelatedGenerationFixture(Path root, State state) {
        this(root, state, Detail.DEFAULT);
    }

    public RelatedGenerationFixture(Path root, State state, Detail detail) {
        this.root = root;
        this.state = state;
        if (state == State.UNBOUND) {
            service = new RetrievalService();
            return;
        }
        var lucene = new LuceneArtifactSearch();
        var graph = new GraphSnapshotStore();
        var manifests = new IndexingManifestStore();
        try {
            if (state == State.INDEXED) {
                boolean sparse = detail == Detail.SPARSE;
                String path = sparse ? null : "src/main/java/com/example/OrderService.java";
                var evidence = new Evidence("generation-fixture", path, sparse ? null : 1, sparse ? null : 1,
                        sparse ? null : "OrderService", "fixture declaration", Confidence.EXACT);
                var artifact = new Artifact(ID, "java.class", "orders", "OrderService",
                        sparse ? null : "com.example.OrderService", "Order service", "OrderService",
                        sparse ? null : path + ":L1",
                        detail == Detail.ANNOTATED ? Map.of("role", "service") : Map.of(), "generation-fixture", GEN, List.of(evidence));
                lucene.index(List.of(artifact), GEN);
                graph.save(IndexingCoordinator.graphSnapshotPath(root),
                        graph.build(GEN, GEN, List.of(artifact), List.of()));
                manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(
                        GEN, 1, Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
            }
            service = new RetrievalService(null, lucene, new GraphTraversalService(), graph, manifests, root);
        } catch (RuntimeException failure) {
            lucene.close();
            throw failure;
        }
    }

    public RetrievalService service() { return service; }

    public static String prompt(boolean refused) {
        return refused ? "x".repeat(PacketPromptBounds.CEILING + 1) : "OrderService";
    }

    /** Actual inner tool-result text, after the JSON-RPC gateway, MADD and serialization. */
    public String call(String prompt) throws Exception {
        return call(Map.of("prompt", prompt));
    }

    public String call(Map<String, Object> arguments) throws Exception {
        var seam = new MaddSeamTestSupport();
        var status = service.status();
        seam.artifactGen = status.artifactGenerationId();
        seam.graphGen = status.graphGenerationId();
        seam.binding = state == State.UNBOUND ? null : root.toAbsolutePath().toString();
        var tool = new AssembleRelatedContextTool(new McpRetrievalFacade(service));
        seam.gateway.register(tool.descriptor(), tool::handle);
        return seam.callText("assemble_related_context", arguments);
    }

    @Override public void close() { service.release(); }
}
