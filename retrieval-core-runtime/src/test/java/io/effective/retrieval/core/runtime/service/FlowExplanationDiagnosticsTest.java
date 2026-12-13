package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.saveManifest;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.service;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationDiagnosticsTest {
    @TempDir
    Path projectRoot;

    @Test
    void returnsStructuredDiagnosticsForBlankNotIndexedMissingGraphAndUnknownEntry() {
        RetrievalService empty = new RetrievalService();
        assertThat(empty.explainFlow(" ").diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.INVALID_ENTRY_ID);
        assertThat(empty.explainFlow("java.class:Missing").freshnessState())
                .isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(empty.explainFlow("java.class:Missing").diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.NOT_INDEXED);

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        Artifact entry = artifact("java.class:Entry", "java.class", "Entry", "Entry", "role.entry");
        lucene.index(List.of(entry), "generation-1");
        saveManifest(projectRoot, manifestStore, "generation-1", 1);
        RetrievalService missingGraph = service(projectRoot, lucene, new GraphSnapshotStore(), manifestStore);
        assertThat(missingGraph.explainFlow(entry.id()).diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.GRAPH_UNAVAILABLE);

        RetrievalService indexed = indexedService(projectRoot, "generation-2", List.of(entry), List.of());
        assertThat(indexed.explainFlow("java.class:Missing").diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.ENTRY_NOT_FOUND);
        assertThat(indexed.explainFlow(entry.id()).diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW);
    }

    @Test
    void reportsStaleGenerationMismatch() {
        Artifact entry = artifact("java.class:Entry", "java.class", "Entry", "Entry", "role.entry");
        Artifact next = artifact("java.class:Next", "java.class", "Next", "Next", "role.service");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(entry, next), "lucene-generation");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("lucene-generation", "graph-generation", List.of(entry, next),
                        List.of(link(entry.id(), next.id(), "calls"))));
        saveManifest(projectRoot, manifestStore, "lucene-generation", 2);

        assertThat(service(projectRoot, lucene, graphStore, manifestStore).explainFlow(entry.id()).diagnostics())
                .extracting(Diagnostic::code)
                .containsExactly("retrieval.stale_generation");
    }
}
