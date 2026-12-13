package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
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

/** Feature 148: BM25 false-positive diagnostics are scoped to the visible returned page. */
class SearchDiagnosticsVisiblePageTest {
    @TempDir
    Path projectRoot;

    @Test
    void exactContentFirstPageOmitsBm25RiskEvenWhenBm25RowsExistLater() {
        RetrievalService service = service(contentAndBm25Rows());

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls(2), null);

        assertThat(page1.data()).extracting(RankedResult::matchPhase)
                .containsExactly(MatchPhase.CONTENT, MatchPhase.CONTENT);
        assertThat(page1.pageInfo().cursor()).isNotNull();
        assertThat(page1.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
    }

    @Test
    void pageContainingBm25RowsStillEmitsBm25Risk() {
        RetrievalService service = service(contentAndBm25Rows());
        RetrievalControls controls = controls(2);
        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls, null);

        AgentNavigationResponse<RankedResult> page2 =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls,
                        page1.pageInfo().cursor());

        assertThat(page2.data()).extracting(RankedResult::matchPhase)
                .containsExactly(MatchPhase.BM25, MatchPhase.BM25);
        assertThat(page2.diagnostics()).contains("retrieval.bm25_false_positive_risk");
    }

    private List<Artifact> contentAndBm25Rows() {
        return List.of(
                contentChangeset("liquibase.changeset:a_content", "alice:content-a"),
                contentChangeset("liquibase.changeset:b_content", "alice:content-b"),
                bm25Changeset("liquibase.changeset:c_bm25", "alice:legacy-c"),
                bm25Changeset("liquibase.changeset:d_bm25", "alice:legacy-d"));
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-148");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact contentChangeset(String id, String name) {
        return changeset(id, name, "structured content row", Map.of(SearchContentTokens.FIELD, List.of("widget")));
    }

    private static Artifact bm25Changeset(String id, String name) {
        return changeset(id, name, "legacy migration mentions widget in prose only", Map.of());
    }

    private static Artifact changeset(String id, String name, String searchableText, Map<String, Object> fields) {
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3,
                "changeSet", "Liquibase changeSet", Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", name, "db/changelog.xml::" + name,
                "summary", searchableText, "db/changelog.xml:L3", fields, "liquibase", "generation-148",
                List.of(evidence));
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
