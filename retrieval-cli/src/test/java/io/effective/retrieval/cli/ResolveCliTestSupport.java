package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class ResolveCliTestSupport {

    private ResolveCliTestSupport() {
    }

    static RetrievalService indexedService(Path projectRoot, List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "gen-cli-1");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    static Artifact javaClass(String id, String name, String qn) {
        Evidence evidence = new Evidence("t", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, qn, "summary", name, "F.java:L1",
                Map.of(), "t", "gen-cli-1", List.of(evidence));
    }

    static Artifact javaMethod(String id, String name, String qn, String containing) {
        Evidence evidence = new Evidence("t", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "summary", name, "F.java:L1",
                Map.of("containingType", containing), "t", "gen-cli-1", List.of(evidence));
    }
}
