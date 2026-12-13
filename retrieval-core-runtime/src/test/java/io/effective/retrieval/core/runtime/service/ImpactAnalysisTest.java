package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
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

class ImpactAnalysisTest {
    @TempDir
    Path projectRoot;

    @Test
    void givenFreshIndexImpactReturnsCorrectHopsInOrder() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact service = artifact("java.class:com.example.orders.OrderServiceImpl", "java.class",
                "OrderServiceImpl", "com.example.orders.OrderServiceImpl",
                "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13");
        Artifact controller = artifact("java.class:com.example.orders.OrderController", "java.class",
                "OrderController", "com.example.orders.OrderController",
                "src/main/java/com/example/orders/OrderController.java:L3-L13");
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", "orderService",
                "com.example.orders.OrderServiceImpl", "src/main/resources/spring/orders.xml:L3-L3");
        RetrievalService serviceLayer = indexedService("generation-1", List.of(table, service, controller, bean),
                List.of(
                        link(service.id(), table.id(), "reads"),
                        link(controller.id(), service.id(), "calls"),
                        link(bean.id(), service.id(), "configured_as")));

        ImpactResult result = serviceLayer.impact(table.id());

        assertThat(result.originArtifactId()).isEqualTo("db.table:orders");
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:com.example.orders.OrderServiceImpl",
                "java.class:com.example.orders.OrderController",
                "spring.bean:orderService");
        assertThat(result.impacted()).extracting(ImpactHop::hopDistance).containsExactly(1, 2, 2);
        assertThat(result.impacted()).extracting(ImpactHop::linkType)
                .containsExactly("reads", "calls", "configured_as");
        assertThat(result.impacted()).extracting(ImpactHop::sourceLocation).containsExactly(
                "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13",
                "src/main/java/com/example/orders/OrderController.java:L3-L13",
                "src/main/resources/spring/orders.xml:L3-L3");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void givenArtifactWithNoReverseEdgesImpactReturnsEmptyImpactedList() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        RetrievalService service = indexedService("generation-1", List.of(table), List.of());

        ImpactResult result = service.impact(table.id());

        assertThat(result.impacted()).isEmpty();
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        // Feature 200 — the honest-zero is now self-explaining: exactly one INFO impact.no_dependents
        // diagnostic naming the origin. status/totals/uncertainty are unchanged (pageInfo.total==0).
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.no_dependents");
        Diagnostic noDependents = result.diagnostics().getFirst();
        assertThat(noDependents.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO);
        assertThat(noDependents.affectedArtifactIds()).containsExactly(table.id());
        assertThat(result.pageInfo().total()).isZero();
    }

    @Test
    void givenArtifactWithDependentsImpactHasNoNoDependentsDiagnostic() {
        // Feature 200 (FR-002, absence) — a non-empty enriched set carries NO impact.no_dependents.
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact service = artifact("java.class:com.example.OrderServiceImpl", "java.class",
                "OrderServiceImpl", "com.example.OrderServiceImpl", "src/OrderServiceImpl.java:L1-L5");
        RetrievalService serviceLayer = indexedService("generation-1", List.of(table, service),
                List.of(link(service.id(), table.id(), "reads")));

        ImpactResult result = serviceLayer.impact(table.id());

        assertThat(result.impacted()).isNotEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.no_dependents");
    }

    @Test
    void givenLegacyResolvedTableWithNoDependentsStillCarriesNoDependents() {
        // Feature 200 (FR-002) — a benign co-occurring INFO note (legacy-resolved) does NOT suppress the
        // honest-zero: a legacy-resolved table with zero dependents still gets impact.no_dependents.
        Artifact table = table("SALES", "ORDERS");
        RetrievalService service = indexedService("generation-017", List.of(table), List.of());

        ImpactResult result = service.impact("db.table:ORDERS");

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactlyInAnyOrder(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED, "impact.no_dependents");
    }

    @Test
    void givenUnknownArtifactIdImpactReturnsArtifactNotFoundDiagnostic() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        RetrievalService service = indexedService("generation-1", List.of(table), List.of());

        ImpactResult result = service.impact("nonexistent_xyz");

        assertThat(result.impacted()).isEmpty();
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.artifact_not_found");
    }

    @Test
    void givenInvalidArtifactIdImpactReturnsStructuredDiagnostic() {
        RetrievalService service = indexedService("generation-1", List.of(), List.of());

        ImpactResult result = service.impact(" ");

        assertThat(result.originArtifactId()).isEqualTo("<blank>");
        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.invalid_artifact_id");
    }

    @Test
    void givenNotIndexedImpactReturnsNotIndexedFreshnessState() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore());

        ImpactResult result = service.impact("db.table:orders");

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.not_indexed");
    }

    @Test
    void givenStaleFreshnessImpactIncludesStaleDiagnostic() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact serviceArtifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService", "src/OrderService.java:L1-L5");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(table, serviceArtifact), "lucene-generation");
        GraphSnapshot snapshot = graphStore.build("lucene-generation", "graph-generation",
                List.of(table, serviceArtifact), List.of(link(serviceArtifact.id(), table.id(), "reads")));
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        saveManifest(manifestStore, "lucene-generation", 2);
        RetrievalService service = service(lucene, graphStore, manifestStore);

        ImpactResult result = service.impact(table.id());

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:OrderService");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("retrieval.stale_generation");
    }

    @Test
    void givenLoadedSnapshotGenerationDiffersFromLuceneImpactReportsStale() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact serviceArtifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService", "src/OrderService.java:L1-L5");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(table, serviceArtifact), "generation-1");
        // Snapshot reports a DIFFERENT graphGenerationId than Lucene's currentGenerationId.
        // This simulates a situation where the graph snapshot was overwritten by a new indexing run
        // but the Lucene index has not been updated yet. Impact should detect the divergence via
        // snapshotIsStale() and report STALE with the retrieval.stale_generation diagnostic.
        GraphSnapshotStore graphStore = new StaleGraphSnapshotStore(
                List.of(table, serviceArtifact), List.of(link(serviceArtifact.id(), table.id(), "reads")));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        saveManifest(manifestStore, "generation-1", 2);
        RetrievalService service = service(lucene, graphStore, manifestStore);

        ImpactResult result = service.impact(table.id());

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:OrderService");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("retrieval.stale_generation");
    }


    @Test
    void givenCyclicGraphImpactIncludesCycleDetectedDiagnosticAndNoDuplicateOrigin() {
        Artifact origin = artifact("artifact:A", "artifact", "A", "A", "src/A.java:L1-L5");
        Artifact dependent = artifact("artifact:B", "artifact", "B", "B", "src/B.java:L1-L5");
        RetrievalService service = indexedService("generation-1", List.of(origin, dependent),
                List.of(link(origin.id(), dependent.id(), "calls"), link(dependent.id(), origin.id(), "calls")));

        ImpactResult result = service.impact(origin.id());

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:B");
        // Feature 200 (FR-002) — the cycle-empty case is already explained by impact.cycle_detected and is
        // NOT double-annotated with impact.no_dependents (here enriched is non-empty anyway; the explicit
        // cycle-with-empty-enriched suppression is covered by givenCycleWithEmptyEnrichedHasNoNoDependents).
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.cycle_detected");
    }

    @Test
    void givenCycleWithEmptyEnrichedHasNoNoDependents() {
        // Feature 200 (FR-002) — a self-loop origin: the only reverse edge is the origin onto itself, so the
        // traversal detects a cycle AND yields an empty enriched set. Only impact.cycle_detected is present;
        // impact.no_dependents is suppressed (no double annotation).
        Artifact origin = artifact("artifact:Self", "artifact", "Self", "Self", "src/Self.java:L1-L5");
        RetrievalService service = indexedService("generation-1", List.of(origin),
                List.of(link(origin.id(), origin.id(), "calls")));

        ImpactResult result = service.impact(origin.id());

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.cycle_detected");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.no_dependents");
    }

    @Test
    void givenSizeBoundedEmptyPageHasNoNoDependentsDiagnostic() {
        // Feature 200 (FR-001) — emptiness is judged on the FULL pre-pagination enriched set, NOT page.hops().
        // A single dependent whose serialized size exceeds max_response_size leaves page.hops() empty (via
        // impact.response_item_exceeds_bound) while enriched is non-empty → NO impact.no_dependents.
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact dependent = artifact("java.class:com.example.OrderServiceImpl", "java.class",
                "OrderServiceImpl", "com.example.OrderServiceImpl", "src/OrderServiceImpl.java:L1-L5");
        RetrievalService service = indexedService("generation-1", List.of(table, dependent),
                List.of(link(dependent.id(), table.id(), "reads")));
        // maxResponseSize=1 forces the single dependent to be skipped (response_item_exceeds_bound).
        RetrievalControls controls = new RetrievalControls(0.25, 20, 1, 8, 8, 200,
                true, Set.of(), Set.of());

        ImpactResult result = service.impact(new ImpactQuery(table.id(), controls, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.pageInfo().total()).isEqualTo(1); // enriched is non-empty
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.response_item_exceeds_bound")
                .doesNotContain("impact.no_dependents");
    }

    @Test
    void givenInvalidCursorWithDependentsHasInvalidCursorDiagnosticAndNoNoDependents() {
        // Feature 200 (FR-002, absence) — a malformed cursor resets the page to offset 0 and emits
        // impact.invalid_cursor (WARN). The FULL enriched set is still non-empty, so impact.no_dependents
        // MUST NOT fire: the honest-zero is judged on enriched, never on the decoded/reset page view.
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        Artifact dependent = artifact("java.class:com.example.OrderServiceImpl", "java.class",
                "OrderServiceImpl", "com.example.OrderServiceImpl", "src/OrderServiceImpl.java:L1-L5");
        RetrievalService service = indexedService("generation-1", List.of(table, dependent),
                List.of(link(dependent.id(), table.id(), "reads")));
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());

        ImpactResult result = service.impact(new ImpactQuery(table.id(), controls, "not-a-valid-cursor"));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:com.example.OrderServiceImpl");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.invalid_cursor")
                .doesNotContain("impact.no_dependents");
    }

    @Test
    void givenImpactQueryCursorResumesFromCorrectOffset() {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        List<Artifact> artifacts = new java.util.ArrayList<>(List.of(table));
        List<Link> links = new java.util.ArrayList<>();
        for (int index = 1; index <= 5; index++) {
            Artifact dependent = artifact("java.class:Dependent" + index, "java.class", "Dependent" + index,
                    "com.example.Dependent" + index, "src/Dependent" + index + ".java:L1-L3");
            artifacts.add(dependent);
            links.add(link(dependent.id(), table.id(), "reads"));
        }
        RetrievalService service = indexedService("generation-1", artifacts, links);
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200,
                true, Set.of(), Set.of());

        ImpactResult firstPage = service.impact(new ImpactQuery(table.id(), controls, null));
        ImpactResult secondPage = service.impact(new ImpactQuery(table.id(), controls,
                firstPage.continuation().cursor()));

        assertThat(firstPage.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent1", "java.class:Dependent2");
        assertThat(firstPage.continuation().hasMore()).isTrue();
        assertThat(firstPage.continuation().offset()).isEqualTo(2);
        assertThat(secondPage.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent3", "java.class:Dependent4");
        assertThat(secondPage.continuation().offset()).isEqualTo(4);
    }

    @Test
    void legacyDatabaseTableImpactResolvesWhenUnambiguous() {
        Artifact table = table("SALES", "ORDERS");
        Artifact serviceArtifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService", "src/OrderService.java:L1-L5");
        RetrievalService service = indexedService("generation-017", List.of(table, serviceArtifact),
                List.of(link(serviceArtifact.id(), table.id(), "reads")));

        ImpactResult result = service.impact("db.table:ORDERS");

        assertThat(result.originArtifactId()).isEqualTo(table.id());
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:OrderService");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void legacyDatabaseTableImpactRefusesAmbiguousCandidates() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");
        Artifact serviceArtifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService", "src/OrderService.java:L1-L5");
        RetrievalService service = indexedService("generation-017", List.of(sales, archive, serviceArtifact),
                List.of(link(serviceArtifact.id(), sales.id(), "reads"), link(serviceArtifact.id(), archive.id(), "reads")));

        ImpactResult result = service.impact("db.table:ORDERS");

        assertThat(result.originArtifactId()).isEqualTo("db.table:ORDERS");
        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(result.diagnostics().getFirst().affectedArtifactIds()).containsExactly(archive.id(), sales.id());
    }

    private RetrievalService indexedService(String generationId, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, generationId);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(generationId, generationId, artifacts, links));
        saveManifest(manifestStore, generationId, artifacts.size());
        return service(lucene, graphStore, manifestStore);
    }

    private RetrievalService service(
            LuceneArtifactSearch lucene,
            GraphSnapshotStore graphStore,
            IndexingManifestStore manifestStore
    ) {
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private void saveManifest(IndexingManifestStore manifestStore, String generationId, int artifactCount) {
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest(generationId,
                artifactCount, Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence evidence = new Evidence("impact-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "impact-test",
                "fixture-generation", List.of(evidence));
    }

    private Artifact table(String schema, String tableName) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "test");
        Evidence evidence = new Evidence("impact-test", "db/schema.sql", 1, 1, tableName, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                "db/schema.sql:L1-L1", identity.fields(), "impact-test", "fixture-generation",
                List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("impact-test", "src/link.xml", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "impact-test", "fixture-generation", List.of(evidence));
    }

    /**
     * A GraphSnapshotStore that always returns a snapshot whose graphGenerationId is
     * "stale-graph-generation", which differs from the Lucene currentGenerationId "generation-1".
     * This is used to test that impact() detects the divergence via snapshotIsStale() and reports STALE.
     */
    private static final class StaleGraphSnapshotStore extends GraphSnapshotStore {
        private final List<Artifact> artifacts;
        private final List<Link> links;

        private StaleGraphSnapshotStore(List<Artifact> artifacts, List<Link> links) {
            this.artifacts = artifacts;
            this.links = links;
        }

        @Override
        public GraphSnapshot load(Path file) {
            return build("generation-1", "stale-graph-generation", artifacts, links);
        }
    }
}
