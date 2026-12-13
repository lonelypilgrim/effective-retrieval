package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.ResolutionQuery;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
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

class RetrievalServiceAgentResponseTest {
    @TempDir
    Path projectRoot;

    @Test
    void wiredAgentSearchPreservesTruncationMetadataAndStableHandles() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:AlphaOrderService", "AlphaOrderService", Confidence.EXACT),
                artifact("java.class:BetaOrderService", "BetaOrderService", Confidence.HEURISTIC),
                artifact("java.class:GammaOrderService", "GammaOrderService", Confidence.HEURISTIC)),
                "generation-007");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore());
        RetrievalControls controls = new RetrievalControls(0.0, 3, 360, 8, 8, 50, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls);

        assertThat(response.generationId()).isEqualTo("generation-007");
        assertThat(response.truncated()).isTrue();
        assertThat(response.continuation().cursor()).isNotBlank();
        assertThat(response.continuation().cursor()).doesNotContain("OrderService");
        assertThat(response.followupHandles()).containsExactly("java.class:AlphaOrderService");
        assertThat(response.diagnostics()).containsExactly("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        assertThat(response.responseConfidence().highest()).isEqualTo(Confidence.EXACT);
        assertThat(response.responseConfidence().lowest()).isEqualTo(Confidence.EXACT);
        assertThat(response.responseConfidence().countsByBand()).containsExactly(Map.entry("EXACT", 1));
    }

    @Test
    void wiredGetArtifactUsesLuceneLookupWithOriginalCaseFields() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:com.example.OrderService", "OrderService")), "generation-007");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore());

        Artifact artifact = service.getArtifact("JAVA.CLASS:COM.EXAMPLE.ORDERSERVICE").orElseThrow();

        assertThat(artifact.id()).isEqualTo("java.class:com.example.OrderService");
        assertThat(artifact.name()).isEqualTo("OrderService");
        assertThat(artifact.qualifiedName()).isEqualTo("com.example.OrderService");
        assertThat(artifact.generationId()).isEqualTo("generation-007");
    }

    @Test
    void wiredTraceReportsStaleWhenManifestExistsButGraphSnapshotIsMissing() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(artifact("java.class:OrderService", "OrderService")), "generation-007");
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-007",
                1, Map.of("java.class", 1), List.of(), List.of(), "2026-05-17T02:00:00Z"));
        RetrievalService service = service(lucene, new GraphSnapshotStore(), manifestStore);

        RetrievalService.TracePathResult result = service.tracePath("java.class:OrderService", "db.table:orders");

        assertThat(result.freshness()).isEqualTo("STALE");
        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("retrieval.stale_generation");
    }

    @Test
    void wiredSearchForAgentReportsNoResultsForIndexedEmptyResultSet() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:OrderService", "OrderService")), "generation-007");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("InvoiceController",
                "java.class", "orders", RetrievalControls.defaults());

        assertThat(response.data()).isEmpty();
        // Feature 516 (FR-005): no artifact is named InvoiceController, so the page is marked (507) and says so.
        assertThat(response.queryGrounding() != null || response.refinementHints().stream()
                .anyMatch(hint -> "search.no_exact_match".equals(hint.reason()))).as("marked").isTrue();
        assertThat(response.summary()).isEqualTo("0 ranked result(s); none is named by the request (noExactMatch)");
        assertThat(response.diagnostics()).containsExactly("retrieval.over_constrained");
        assertThat(response.responseConfidence().highest()).isNull();
        assertThat(response.responseConfidence().lowest()).isNull();
        assertThat(response.responseConfidence().countsByBand()).isEmpty();
    }

    @Test
    void wiredGetAndSearchResolveUnambiguousLegacyDatabaseTableReferences() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Artifact table = table("SALES", "ORDERS");
        lucene.index(List.of(table), "generation-017");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore());

        Artifact resolved = service.getArtifact("db.table:ORDERS").orElseThrow();
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("db.table:ORDERS",
                "db.table", null, RetrievalControls.defaults());
        ArtifactLookupResult lookup = service.resolve(new ResolutionQuery(Set.of("db.table"),
                null, "db.table:ORDERS", null, null, Map.of(), null, 5));

        assertThat(resolved.id()).isEqualTo(table.id());
        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(table.id());
        assertThat(response.data().getFirst().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(response.responseConfidence().countsByBand()).containsExactly(Map.entry("EXACT", 1));
        assertThat(response.data().getFirst().matchedFields()).containsExactly("legacyId");
        assertThat(response.diagnostics()).containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
        assertThat(lookup.state()).isEqualTo(ResolutionState.UNIQUE);
        assertThat(lookup.candidates()).containsExactly(table.id());
        assertThat(lookup.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void wiredSearchRefusesAmbiguousLegacyDatabaseTableReferencesWithCandidateHandles() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");
        lucene.index(List.of(sales, archive), "generation-017");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("db.table:ORDERS",
                "db.table", null, RetrievalControls.defaults());

        assertThat(service.getArtifact("db.table:ORDERS")).isEmpty();
        assertThat(response.data()).isEmpty();
        assertThat(response.followupHandles()).containsExactly(archive.id(), sales.id());
        assertThat(response.diagnostics()).containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
    }

    private RetrievalService service(
            LuceneArtifactSearch lucene,
            GraphSnapshotStore graphStore,
            IndexingManifestStore manifestStore
    ) {
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore, projectRoot);
    }

    private Artifact artifact(String id, String name) {
        return artifact(id, name, Confidence.EXACT);
    }

    private Artifact artifact(String id, String name, Confidence confidence) {
        Evidence evidence = new Evidence("agent-test", "src/" + name + ".java", 1, 2, name,
                "fixture", confidence);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name,
                "summary " + name, "OrderService " + name + " agent retrieval text",
                evidence.sourcePath() + ":L1-L2", Map.of(), "agent-test", "fixture-generation",
                List.of(evidence));
    }

    private Artifact table(String schema, String tableName) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "test");
        Evidence evidence = new Evidence("agent-table-test", "db/schema.sql", 1, 1, tableName,
                "fixture", Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                "db/schema.sql:L1-L1", identity.fields(), "agent-table-test", "fixture-generation",
                List.of(evidence));
    }
}
