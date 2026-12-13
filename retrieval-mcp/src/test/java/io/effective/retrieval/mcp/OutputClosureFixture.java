package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.AssembleReviewContextTool;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Feature 440 — a real indexed graph that makes every relocated output definition of
 * {@code get_architecture}, {@code assemble_fix_context} and {@code assemble_review_context} appear in a real
 * reply. {@code Svc} declares {@code Svc#handle()}; {@code handle} is called by {@link #CALLERS} methods (one
 * more than {@link FixContextReadModel#MAX_CALLERS}, so the callers section truncates and the
 * truncation-conditional {@code packingEvidence} is emitted) and calls {@code Dep#run()}. Every artifact and
 * link carries exact evidence with a source path, so the file lists are populated.
 */
final class OutputClosureFixture implements AutoCloseable {
    enum State { UNBOUND, INDEXED }

    static final String GEN = "gen-440";
    static final int CALLERS = FixContextReadModel.MAX_CALLERS + 1;
    static final String SVC = "java.class:com.example.Svc";
    static final String HANDLE = "java.method:com.example.Svc#handle()";
    static final String DEP = "java.class:com.example.Dep";
    static final String RUN = "java.method:com.example.Dep#run()";
    static final String UNKNOWN = "java.method:com.example.Missing#none()";

    private final RetrievalService service;
    private final Path root;
    private final State state;

    OutputClosureFixture(Path root, State state) {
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
            List<Artifact> artifacts = new ArrayList<>();
            List<Link> links = new ArrayList<>();
            type(artifacts, links, "Svc", SVC, HANDLE, "handle");
            type(artifacts, links, "Dep", DEP, RUN, "run");
            links.add(link(HANDLE, "calls", RUN, "com/example/Svc.java", 3));
            for (int i = 0; i < CALLERS; i++) {
                String name = "Caller" + i;
                String method = "java.method:com.example." + name + "#call()";
                type(artifacts, links, name, "java.class:com.example." + name, method, "call");
                links.add(link(method, "calls", HANDLE, "com/example/" + name + ".java", 3));
            }
            lucene.index(artifacts, GEN);
            graph.save(IndexingCoordinator.graphSnapshotPath(root), graph.build(GEN, GEN, artifacts, links));
            manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(
                    GEN, 1, Map.of(), List.of(), List.of(), "2026-11-11T00:00:00Z"));
            service = new RetrievalService(null, lucene, new GraphTraversalService(), graph, manifests, root);
        } catch (RuntimeException failure) {
            lucene.close();
            throw failure;
        }
    }

    /** A class in its own source file declaring one method, both with exact evidence. */
    private static void type(List<Artifact> artifacts, List<Link> links, String simple, String classId,
            String methodId, String methodName) {
        String path = "src/main/java/com/example/" + simple + ".java";
        artifacts.add(artifact(classId, "java.class", simple, "com.example." + simple, path, 1, 9));
        artifacts.add(artifact(methodId, "java.method", methodName, "com.example." + simple + "#" + methodName + "()",
                path, 2, 5));
        links.add(link(classId, "declares", methodId, "com/example/" + simple + ".java", 2));
    }

    private static Artifact artifact(String id, String kind, String name, String qualified, String path, int start,
            int end) {
        return new Artifact(id, kind, "orders", name, qualified, name, name, path + ":L" + start + "-L" + end,
                Map.of(), "closure-fixture", GEN,
                List.of(new Evidence("closure-fixture", path, start, end, name, "fixture declaration",
                        Confidence.EXACT)));
    }

    private static Link link(String source, String type, String target, String file, int line) {
        String path = "src/main/java/" + file;
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture " + type, Map.of(), "closure-fixture", GEN,
                List.of(new Evidence("closure-fixture", path, line, line, type, "fixture " + type, Confidence.EXACT)));
    }

    RetrievalService service() {
        return service;
    }

    /** The actual inner tool-result text after the JSON-RPC gateway, MADD and serialization. */
    String call(String tool, Map<String, Object> arguments) throws Exception {
        var seam = new MaddSeamTestSupport();
        var status = service.status();
        seam.artifactGen = status.artifactGenerationId();
        seam.graphGen = status.graphGenerationId();
        seam.binding = state == State.UNBOUND ? null : root.toAbsolutePath().toString();
        var facade = new McpRetrievalFacade(service);
        Function<McpRetrievalFacade, PluginToolRegistration> tools = switch (tool) {
            case "get_architecture" -> f -> {
                var t = new GetArchitectureTool(f);
                return new PluginToolRegistration(t.descriptor(), t::handle);
            };
            case "assemble_fix_context" -> f -> {
                var t = new AssembleFixContextTool(f);
                return new PluginToolRegistration(t.descriptor(), t::handle);
            };
            case "assemble_review_context" -> f -> {
                var t = new AssembleReviewContextTool(f);
                return new PluginToolRegistration(t.descriptor(), t::handle);
            };
            default -> throw new IllegalArgumentException("not a 440 tool: " + tool);
        };
        PluginToolRegistration registration = tools.apply(facade);
        seam.gateway.register(registration.descriptor(), registration.handler());
        return seam.callText(tool, arguments);
    }

    private record PluginToolRegistration(PluginToolDescriptor descriptor,
            Function<Map<String, Object>, Object> handler) { }

    @Override
    public void close() {
        service.release();
    }
}
