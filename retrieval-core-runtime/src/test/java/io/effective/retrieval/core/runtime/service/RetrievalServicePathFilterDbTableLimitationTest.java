package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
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

/**
 * Feature 091b (T027, FR-013, D-2): KNOWN-LIMITATION characterization test.
 *
 * <p>D-2: the merged {@code db.table} {@code sourceLocation} is determined by the first-indexed
 * producer's file path (first-indexed-producer-wins). This is a pre-existing index property,
 * OUT of scope to change for this feature. The pathFilter is applied against WHATEVER path is
 * stored in the index.
 *
 * <p>These tests PIN the first-indexed-producer-wins behavior so any future change is visible:
 * <ul>
 *   <li>A glob that matches the stored path INCLUDES the artifact.
 *   <li>A glob that does NOT match the stored path EXCLUDES the artifact (even if another
 *       producer's file would have matched).
 * </ul>
 *
 * <p><strong>KNOWN LIMITATION</strong>: "multi-producer path identity" — when a {@code db.table}
 * artifact is backed by multiple source files (e.g. a Hibernate {@code .hbm.xml} AND a
 * Liquibase {@code .sql} changeset), the pathFilter is applied against ONLY the stored
 * {@code sourceLocation} (the first-indexed producer's file). A pathFilter targeting the
 * SECOND producer's file type (e.g. {@code **&#47;*.sql} when the stored path is {@code **&#47;*.hbm.xml})
 * will exclude the artifact even though it has a backing SQL file. Follow-up feature:
 * "multi-producer path identity" (not in scope for 091b).
 */
class RetrievalServicePathFilterDbTableLimitationTest {
    @TempDir
    Path projectRoot;

    private static final String GENERATION = "generation-091b-dbtable";

    /**
     * A db.table artifact whose stored sourceLocation is a Hibernate mapping file (first-indexed
     * producer). Used to pin the first-indexed-producer-wins behavior.
     */
    private Artifact hbmBackedTable() {
        Evidence hbmEvidence = new Evidence("d2-pin-test", "src/main/resources/hibernate/Order.hbm.xml",
                1, 30, "class name='com.example.Order' table='ORDERS'", "fixture", Confidence.EXACT);
        return new Artifact(
                "db.table:catalog=app;schema=public;table=ORDERS", "db.table", "orders",
                "ORDERS", "public.ORDERS", "summary ORDERS", "ORDERS table",
                "src/main/resources/hibernate/Order.hbm.xml:L1",
                Map.of("legacyId", "db.table:ORDERS"),
                "hbm-source", GENERATION, List.of(hbmEvidence));
    }

    private RetrievalService service(Artifact... artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifacts), GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    private RetrievalControls controls(QueryFilters filters) {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryFilters(filters);
    }

    /**
     * KNOWN-LIMITATION PIN: a glob that MATCHES the stored .hbm.xml path includes the artifact.
     */
    @Test
    void pathFilterMatchingStoredHbmPathIncludesTable() {
        // D-2: stored path is the .hbm.xml file (first-indexed-producer-wins).
        // A glob matching .hbm.xml INCLUDES the artifact.
        QueryFilters hbmFilter = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/*.hbm.xml"));
        AgentNavigationResponse<RankedResult> response = service(hbmBackedTable())
                .searchArtifactsForAgent("db.table:ORDERS", null, null, controls(hbmFilter), null);

        // The artifact IS returned because its stored path matches **/*.hbm.xml.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .contains("db.table:catalog=app;schema=public;table=ORDERS");
    }

    /**
     * KNOWN-LIMITATION PIN: a glob targeting a DIFFERENT producer's file type EXCLUDES the
     * artifact, even though a backing file of that type conceptually exists.
     *
     * <p>This is the known-limitation: pathFilter is applied against the stored path only
     * (first-indexed-producer-wins). Multi-producer path identity is a follow-up.
     */
    @Test
    void pathFilterTargetingSecondProducerFileTypeExcludesTable() {
        // D-2 KNOWN LIMITATION: the stored path is .hbm.xml but caller filters for *.sql.
        // The artifact is EXCLUDED because no stored path matches **/*.sql.
        QueryFilters sqlFilter = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/*.sql"));
        AgentNavigationResponse<RankedResult> response = service(hbmBackedTable())
                .searchArtifactsForAgent("db.table:ORDERS", null, null, controls(sqlFilter), null);

        // KNOWN LIMITATION: excluded even though a SQL file would also define this table.
        // The stored sourceLocation (the hbm.xml path) does not match **/*.sql.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .doesNotContain("db.table:catalog=app;schema=public;table=ORDERS");
    }

    /**
     * Sanity pin: an empty pathFilter leaves the db.table searchable as before (zero-drift).
     */
    @Test
    void emptyPathFilterIsNoOpForDbTable() {
        QueryFilters empty = QueryFilters.empty();
        AgentNavigationResponse<RankedResult> response = service(hbmBackedTable())
                .searchArtifactsForAgent("db.table:ORDERS", null, null, controls(empty), null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .contains("db.table:catalog=app;schema=public;table=ORDERS");
    }
}
