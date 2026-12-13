package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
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

/** Feature 148: service-level cursor replay preserves source-status-aware global ordering. */
class SearchCursorSourceStatusOrderTest {
    @TempDir
    Path projectRoot;

    @Test
    void cursorReplayContinuesGeneratedAwareOrderingWithoutGapsOrDuplicates() {
        RetrievalService service = service(List.of(
                changeset("liquibase.changeset:a_generated_create", List.of("widget"), List.of(),
                        ContentSourceStatus.GENERATED),
                changeset("liquibase.changeset:b_generated_reference", List.of(), List.of("widget"),
                        ContentSourceStatus.GENERATED),
                changeset("liquibase.changeset:m_unspecified_create", List.of("widget"), List.of(), null),
                changeset("liquibase.changeset:z_primary_create", List.of("widget"), List.of(),
                        ContentSourceStatus.PRIMARY)));
        RetrievalControls controls = controls(2);

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls, null);
        AgentNavigationResponse<RankedResult> page2 =
                service.searchArtifactsForAgent("widget", "liquibase.changeset", null, controls,
                        page1.pageInfo().cursor());

        assertThat(page1.pageInfo().cursor()).isNotNull();
        assertThat(page1.data()).extracting(RankedResult::artifactId).containsExactly(
                "liquibase.changeset:z_primary_create",
                "liquibase.changeset:m_unspecified_create");
        assertThat(page2.data()).extracting(RankedResult::artifactId).containsExactly(
                "liquibase.changeset:a_generated_create",
                "liquibase.changeset:b_generated_reference");
        assertThat(page1.data()).extracting(RankedResult::artifactId)
                .doesNotContainAnyElementsOf(page2.data().stream().map(RankedResult::artifactId).toList());
        assertThat(page1.data().getFirst().contentMatch().sourceStatus()).isEqualTo(ContentSourceStatus.PRIMARY);
        assertThat(page2.data().getFirst().contentMatch().sourceStatus()).isEqualTo(ContentSourceStatus.GENERATED);
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-148");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact changeset(
            String id,
            List<String> created,
            List<String> referenced,
            ContentSourceStatus sourceStatus
    ) {
        List<String> union = new ArrayList<>(created);
        for (String value : referenced) {
            if (!union.contains(value)) {
                union.add(value);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchContentTokens.FIELD, List.copyOf(union));
        if (!created.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, List.copyOf(created));
        }
        if (sourceStatus != null) {
            fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, sourceStatus.name());
        }
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3,
                "changeSet", "Liquibase changeSet", Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml " + String.join(" ", union), "db/changelog.xml:L3",
                fields, "liquibase", "generation-148", List.of(evidence));
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
