package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 132 — service-level regression for benchmark row 086 through the REAL Lucene path (NOT the
 * in-memory matchesFilters fallback, which is unchanged). A type+member required-token search returns
 * the method instead of {@code retrieval.no_results}.
 */
class RequiredTokenMatchingTest {

    @TempDir
    Path projectRoot;

    private static final String METHOD_ID =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";

    private RetrievalService indexed() {
        Artifact method = new Artifact(METHOD_ID, "java.method", "api", "savePatient",
                "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "summary",
                "save patient persist aggregate", "src/PatientServiceImpl.java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/PatientServiceImpl.java", 10, 10, "", "fixture",
                        Confidence.EXACT)));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(method), "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", List.of(method), List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", 1, Map.of(), List.of(), List.of(), "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
    }

    private RetrievalControls withRequired(String... tokens) {
        return RetrievalControls.defaults().withQueryFilters(
                new QueryFilters(Set.of(), Set.of(), Set.of(tokens), Set.of(), TestScope.ANY, Set.of()));
    }

    @Test
    void typeAndMemberRequiredTokensReturnTheMethodNotNoResults() {
        RetrievalService service = indexed();
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "PatientServiceImpl savePatient", null, null,
                withRequired("PatientServiceImpl", "savePatient"), null);

        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(METHOD_ID);  // SC-001
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
    }

    @Test
    void requiredTokenMatchingNothingGenuinelyReturnsNoResults() {
        RetrievalService service = indexed();
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "PatientServiceImpl savePatient", null, null, withRequired("NoSuchTypeXyz"), null);

        assertThat(response.data()).isEmpty();                                       // SC-003
        assertThat(response.diagnostics()).contains("retrieval.no_results");
    }
}
