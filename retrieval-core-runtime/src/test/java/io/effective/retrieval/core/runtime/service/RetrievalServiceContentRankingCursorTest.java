package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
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
 * Feature 146 (T023): the defines-first-then-artifactId order is preserved across cursor pagination — a
 * page boundary that splits the defines→references transition produces no duplicated or skipped result,
 * and the paged walk reconstructs the same ordered list as a single large retrieval.
 */
class RetrievalServiceContentRankingCursorTest {

    @TempDir
    Path projectRoot;

    private static Artifact changeset(String id, List<String> created, List<String> referenced) {
        List<String> union = new ArrayList<>(created);
        for (String r : referenced) {
            if (!union.contains(r)) {
                union.add(r);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!union.isEmpty()) {
            fields.put(SearchContentTokens.FIELD, List.copyOf(union));
        }
        if (!created.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, List.copyOf(created));
        }
        Evidence ev = new Evidence("liquibase", "db/changelog.xml", 3, 3, "changeSet", "fixture",
                Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml " + String.join(" ", union), "db/changelog.xml:L3",
                fields, "liquibase", "generation-146", List.of(ev));
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-146");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 131072, 8, 8, 200, true, Set.of(), Set.of());
    }

    @Test
    void definesFirstOrderSurvivesCursorPaginationWithNoDuplicatesOrGaps() {
        // 2 creators (DEFINES) with HIGH artifactIds + 4 alters (REFERENCES) with LOW artifactIds.
        List<Artifact> artifacts = List.of(
                changeset("liquibase.changeset:y_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:z_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter", List.of(), List.of("widget")),
                changeset("liquibase.changeset:b_alter", List.of(), List.of("widget")),
                changeset("liquibase.changeset:c_alter", List.of(), List.of("widget")),
                changeset("liquibase.changeset:d_alter", List.of(), List.of("widget")));
        RetrievalService service = service(artifacts);

        AgentNavigationResponse<RankedResult> all =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls(20), null);
        List<String> expected = all.data().stream().map(RankedResult::artifactId).toList();

        // Expected total order: both DEFINES (artifactId asc) then all REFERENCES (artifactId asc).
        assertThat(expected).containsExactly(
                "liquibase.changeset:y_create", "liquibase.changeset:z_create",
                "liquibase.changeset:a_alter", "liquibase.changeset:b_alter",
                "liquibase.changeset:c_alter", "liquibase.changeset:d_alter");
        // Roles: first two DEFINES, rest REFERENCES.
        assertThat(all.data().get(0).contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(all.data().get(1).contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(all.data().get(2).contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);

        // Walk one result per page (boundary falls between every adjacent pair, incl. the DEFINES→REFERENCES
        // transition between z_create and a_alter).
        List<String> paged = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            AgentNavigationResponse<RankedResult> page =
                    service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls(1), cursor);
            paged.addAll(page.data().stream().map(RankedResult::artifactId).toList());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
        } while (cursor != null && guard++ < 100);

        assertThat(paged).containsExactlyElementsOf(expected); // same order, no dup, no gap
    }
}
