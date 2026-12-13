package io.effective.retrieval.tests.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 148 scorecard: permanent OpenMRS rows 022/060 checks for Liquibase generated snapshot ranking
 * and exact-page BM25 diagnostic cleanup.
 */
class OpenMrsLiquibaseGeneratedRankingScorecardTest {
    private static final String SNAPSHOT =
            "api/src/main/resources/org/openmrs/liquibase/snapshots/schema-only/liquibase-schema-only-2.7.x.xml";

    @TempDir
    Path projectRoot;

    @Test
    void row022GlobalPropertyRanksPrimaryEvidenceBeforeGeneratedSnapshots() {
        assertOpenMrsLiquibaseRow("022", "global_property");
    }

    @Test
    void row060ConceptClassRanksPrimaryEvidenceBeforeGeneratedSnapshots() {
        assertOpenMrsLiquibaseRow("060", "concept_class");
    }

    private void assertOpenMrsLiquibaseRow(String row, String table) {
        RetrievalService service = service(openMrsLikeChangesets(row, table));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(table, "liquibase.changeset", null, controls(2), null);

        assertThat(response.data()).hasSize(2);
        assertThat(response.data()).extracting(RankedResult::matchPhase)
                .containsExactly(MatchPhase.CONTENT, MatchPhase.CONTENT);
        assertThat(response.data().getFirst().artifactId()).contains("runtime");
        assertThat(response.data().getFirst().contentMatch().sourceStatus())
                .isEqualTo(ContentSourceStatus.PRIMARY);
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .noneMatch(id -> id.contains("schema-only"));
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
    }

    private List<Artifact> openMrsLikeChangesets(String row, String table) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(contentChangeset(
                "liquibase.changeset:zz-runtime-" + row,
                "OpenMRS Runtime",
                "runtime-" + row + ".xml",
                table,
                ContentSourceStatus.PRIMARY));
        artifacts.add(contentChangeset(
                "liquibase.changeset:zy-runtime-alter-" + row,
                "OpenMRS Runtime",
                "runtime-alter-" + row + ".xml",
                table,
                ContentSourceStatus.PRIMARY));
        artifacts.add(contentChangeset(
                "liquibase.changeset:aa-schema-only-" + row + ":2.7",
                "Wikum Weerakutti (generated)",
                SNAPSHOT,
                table,
                ContentSourceStatus.GENERATED));
        artifacts.add(contentChangeset(
                "liquibase.changeset:ab-schema-only-" + row + ":2.8",
                "Wikum Weerakutti (generated)",
                SNAPSHOT.replace("2.7", "2.8"),
                table,
                ContentSourceStatus.GENERATED));
        artifacts.add(bm25Changeset(
                "liquibase.changeset:legacy-bm25-" + row,
                "OpenMRS Legacy",
                "legacy-" + row + ".xml",
                table));
        return artifacts;
    }

    private static Artifact contentChangeset(
            String id,
            String author,
            String file,
            String table,
            ContentSourceStatus status
    ) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchContentTokens.FIELD, List.of(table));
        fields.put(SearchContentTokens.DEFINING_FIELD, List.of(table));
        fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, status.name());
        return changeset(id, author, file, "structured change", fields);
    }

    private static Artifact bm25Changeset(String id, String author, String file, String table) {
        return changeset(id, author, file, "legacy prose mentions " + table, Map.of());
    }

    private static Artifact changeset(String id, String author, String file, String searchableText,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("liquibase", file, 3, 3, "changeSet",
                "Liquibase changeSet", Confidence.EXACT);
        String name = author + ":change";
        return new Artifact(id, "liquibase.changeset", "root", name, file + "::" + name,
                "summary", searchableText, file + ":L3", fields, "liquibase", "generation-148",
                List.of(evidence));
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-148");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
