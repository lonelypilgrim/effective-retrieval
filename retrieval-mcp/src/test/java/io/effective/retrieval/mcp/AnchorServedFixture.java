package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 483 (T014, T015): a real {@code search_artifacts} registration over a real Lucene index, a graph
 * snapshot and a manifest, so the subject resolver runs as served; and the request the Bench4BL anchor arm
 * sends ({@code benchmarks/iqloc-bench4bl/adapters/er_service.py}).
 */
final class AnchorServedFixture {

    static final String GEN = "gen-483-live";

    private AnchorServedFixture() {
    }

    /** The registered seam, and the same handler, for {@link McpResponseSizer}'s measure of its result object. */
    record Served(MaddSeamTestSupport seam, java.util.function.Function<Map<String, Object>, Object> handler) {
        String text(Map<String, Object> request) throws Exception {
            return seam.callText("search_artifacts", request);
        }

        int gatewayMeasure(Map<String, Object> request) {
            return new McpResponseSizer().estimate(handler.apply(request)).bytes();
        }
    }

    static Served seam(Path projectRoot, List<Artifact> corpus) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(corpus, GEN);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), graphStore.build(GEN, GEN, corpus, List.of()));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, corpus.size(), Map.of(), List.of(), List.of(), "2026-11-21T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, tool);
        return new Served(seam, SearchArtifactsRegistration.handler(tool));
    }

    /** The anchor arm's first-page request; {@code anchor == null} omits the key (served ON since 483 Stage 2). */
    static Map<String, Object> request(String query, Boolean anchor) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", query);
        request.put("maxResults", 100);
        request.put("maxResponseSize", 65_536);
        request.put("detailLevel", "standard");
        request.put("deliveryPolicy", "direct");
        if (anchor != null) {
            request.put("subjectAnchor", anchor);
        }
        return request;
    }

    /** A type whose text carries the query's words once, so it ranks below the fillers but above any floor. */
    static Artifact type(String name) {
        String path = "src/" + name + ".java";
        return artifact("java.class:" + name, "java.class", name, "com.example." + name,
                name + " coordinates the lost confirms channel pipeline", path, Map.of(), 1);
    }

    static Artifact method(String type, String name, String text, int line) {
        return artifact("java.method:com.example." + type + "#" + name, "java.method", name,
                "com.example." + type + "#" + name, text, "src/" + type + ".java",
                Map.of("containingType", "com.example." + type), line);
    }

    static Artifact artifact(String id, String kind, String name, String fqn, String text, String path,
            Map<String, Object> attributes, int line) {
        return new Artifact(id, kind, "root", name, fqn, "summary", text, path, attributes, "test", GEN,
                List.of(new Evidence("test", path, line, line, id, "fixture", Confidence.EXACT)));
    }

    /** {@code count} members of {@code Unrelated} carrying more query words than any anchor row. */
    static List<Artifact> fillerMethods(int count, String extraText) {
        List<Artifact> methods = new java.util.ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            methods.add(method("Unrelated", String.format("confirmsChannel%02d", i),
                    "lost confirms channel " + extraText + " lost confirms channel", i));
        }
        return methods;
    }
}
