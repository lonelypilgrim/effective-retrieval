package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class ResolveSymbolMcpTestSupport {

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
            "java.constructor", List.of(new StructuralAttribute("java.constructor", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));

    private ResolveSymbolMcpTestSupport() {
    }

    static RetrievalService indexedService(Path projectRoot, List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(PROJECTION);
        lucene.index(artifacts, "gen-mcp-1");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    static Artifact javaClass(String id, String name, String qn) {
        Evidence evidence = new Evidence("t", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, qn, "summary", name, "F.java:L1",
                Map.of(), "t", "gen-mcp-1", List.of(evidence));
    }

    static Artifact javaMethod(String id, String name, String qn, String containing) {
        Evidence evidence = new Evidence("t", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "summary", name, "F.java:L1",
                Map.of("containingType", containing), "t", "gen-mcp-1", List.of(evidence));
    }
}
