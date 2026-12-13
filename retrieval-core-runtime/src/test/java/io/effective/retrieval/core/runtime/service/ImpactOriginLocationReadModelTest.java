package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T004, FR-001/FR-002): every resolved {@code impact} reply carries the subject's own served
 * location, equal to what {@code get_artifact} derives for the same artifact; every unresolved reply carries
 * none. All fixtures are synthetic {@code com.acme}.
 */
class ImpactOriginLocationReadModelTest {

    private static final String SERVICE = "java.class:com.acme.inventory.InventoryService";
    private static final String CONTROLLER = "java.class:com.acme.inventory.InventoryController";
    private static final String METHOD = "java.method:com.acme.inventory.InventoryService#reserve(String)";

    @TempDir
    Path projectRoot;

    @Test
    void aResolvedClassCarriesItsServedLocation() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        Artifact controller = artifact(CONTROLLER, "java.class", "InventoryController",
                "src/main/java/com/acme/inventory/InventoryController.java", 3, 20);
        RetrievalService retrieval = index(List.of(service, controller), List.of(link(CONTROLLER, SERVICE, "calls")),
                Set.of(), Set.of());

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.impacted()).isNotEmpty();
        assertThat(result.originLocation()).isEqualTo(new SourceLocation(
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE));
        assertThat(result.originLocation()).isEqualTo(SourceLocationDeriver.served(service));
    }

    @Test
    void aResolvedMethodCarriesItsDeclarationLine() {
        Artifact method = artifact(METHOD, "java.method", "reserve",
                "src/main/java/com/acme/inventory/InventoryService.java", 22, 22);
        Artifact controller = artifact(CONTROLLER, "java.class", "InventoryController",
                "src/main/java/com/acme/inventory/InventoryController.java", 3, 20);
        RetrievalService retrieval = index(List.of(method, controller), List.of(link(CONTROLLER, METHOD, "calls")),
                Set.of(), Set.of());

        ImpactResult result = retrieval.impact(METHOD);

        assertThat(result.originLocation()).isEqualTo(new SourceLocation(
                "src/main/java/com/acme/inventory/InventoryService.java", 22, 22,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE));
    }

    @Test
    void aLegacyTableNameResolvesAndCarriesTheResolvedTablesLocation() {
        Artifact table = table("ACME", "STOCK_ITEM");
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        RetrievalService retrieval = index(List.of(table, service), List.of(link(SERVICE, table.id(), "reads")),
                Set.of(), Set.of());

        ImpactResult result = retrieval.impact("db.table:STOCK_ITEM");

        assertThat(result.originArtifactId()).isEqualTo(table.id());
        assertThat(result.originLocation()).isEqualTo(new SourceLocation("db/acme-schema.sql", 12, 12,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE));
    }

    @Test
    void anHonestZeroStillCarriesTheLocation() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        RetrievalService retrieval = index(List.of(service), List.of(), Set.of(), Set.of());

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.no_dependents");
        assertThat(result.originLocation()).isEqualTo(SourceLocationDeriver.served(service));
    }

    @Test
    void aCycleAnswerStillCarriesTheLocation() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        Artifact controller = artifact(CONTROLLER, "java.class", "InventoryController",
                "src/main/java/com/acme/inventory/InventoryController.java", 3, 20);
        RetrievalService retrieval = index(List.of(service, controller),
                List.of(link(CONTROLLER, SERVICE, "calls"), link(SERVICE, CONTROLLER, "calls")), Set.of(), Set.of());

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.cycle_detected");
        assertThat(result.originLocation()).isEqualTo(SourceLocationDeriver.served(service));
    }

    @Test
    void theLuceneFallbackSuppliesTheLocationWhenTheSnapshotHidesTheOrigin() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        Artifact controller = artifact(CONTROLLER, "java.class", "InventoryController",
                "src/main/java/com/acme/inventory/InventoryController.java", 3, 20);
        RetrievalService retrieval = index(List.of(service, controller), List.of(link(CONTROLLER, SERVICE, "calls")),
                Set.of(SERVICE), Set.of());

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.originLocation()).isEqualTo(SourceLocationDeriver.served(service));
    }

    @Test
    void aResolvedIdWithNoStoredRecordIsUnknownNoneNotAbsent() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        Artifact controller = artifact(CONTROLLER, "java.class", "InventoryController",
                "src/main/java/com/acme/inventory/InventoryController.java", 3, 20);
        // The snapshot says the id exists but resolves no record for it, and Lucene never saw it.
        RetrievalService retrieval = index(List.of(service, controller), List.of(link(CONTROLLER, SERVICE, "calls")),
                Set.of(SERVICE), Set.of(SERVICE));

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.artifact_not_found");
        assertThat(result.originLocation()).isEqualTo(
                new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE));
    }

    @Test
    void unresolvedRepliesCarryNoLocation() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        Artifact archive = table("ARCHIVE", "STOCK_ITEM");
        Artifact live = table("ACME", "STOCK_ITEM");
        RetrievalService retrieval = index(List.of(service, archive, live), List.of(), Set.of(), Set.of());

        assertThat(retrieval.impact("java.class:com.acme.inventory.Missing").originLocation())
                .as("not found").isNull();
        assertThat(retrieval.impact("db.table:STOCK_ITEM").originLocation()).as("ambiguous table").isNull();
        assertThat(retrieval.impact("  ").originLocation()).as("blank id").isNull();
    }

    @Test
    void aNotIndexedProjectCarriesNoLocation() {
        RetrievalService retrieval = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);

        assertThat(retrieval.impact(SERVICE).originLocation()).isNull();
    }

    @Test
    void anUnreadableSnapshotCarriesNoLocation() {
        Artifact service = artifact(SERVICE, "java.class", "InventoryService",
                "src/main/java/com/acme/inventory/InventoryService.java", 5, 48);
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(service), "generation-1");
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1", 1,
                Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        GraphSnapshotStore failing = new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path path) {
                throw new IllegalStateException("unreadable");
            }
        };
        RetrievalService retrieval = new RetrievalService(null, lucene, new GraphTraversalService(), failing,
                manifests, projectRoot);

        ImpactResult result = retrieval.impact(SERVICE);

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("retrieval.stale_generation");
        assertThat(result.originLocation()).isNull();
    }

    private RetrievalService index(List<Artifact> artifacts, List<Link> links, Set<String> hiddenFromSnapshot,
            Set<String> absentFromLucene) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts.stream().filter(a -> !absentFromLucene.contains(a.id())).toList(), "generation-1");
        GraphSnapshotStore real = new GraphSnapshotStore();
        real.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                real.build("generation-1", "generation-1", artifacts, links));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        GraphSnapshotStore serving = hiddenFromSnapshot.isEmpty() ? real : new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path path) {
                return new HidingSnapshot(real.load(path), hiddenFromSnapshot);
            }
        };
        return new RetrievalService(null, lucene, new GraphTraversalService(), serving, manifests, projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name, String path, int start, int end) {
        Evidence evidence = new Evidence("acme-test", path, start, end, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "inventory", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, path + ":L" + start + "-L" + end, Map.of(), "acme-test", "generation-1",
                List.of(evidence));
    }

    private static Artifact table(String schema, String tableName) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "test");
        Evidence evidence = new Evidence("acme-test", "db/acme-schema.sql", 12, 12, tableName, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "inventory", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                "db/acme-schema.sql:L12-L12", identity.fields(), "acme-test", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("acme-test", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "acme-test", "generation-1", List.of(evidence));
    }

    /** Resolves adjacency and existence normally, but no artifact record for the hidden ids. */
    private record HidingSnapshot(GraphSnapshot delegate, Set<String> hidden) implements GraphSnapshot {
        @Override public Optional<Artifact> artifact(String id) {
            return hidden.contains(id) ? Optional.empty() : delegate.artifact(id);
        }
        @Override public String schemaVersion() { return delegate.schemaVersion(); }
        @Override public String artifactGenerationId() { return delegate.artifactGenerationId(); }
        @Override public String graphGenerationId() { return delegate.graphGenerationId(); }
        @Override public long artifactCount() { return delegate.artifactCount(); }
        @Override public long linkCount() { return delegate.linkCount(); }
        @Override public boolean exists(String id) { return delegate.exists(id); }
        @Override public Iterable<Artifact> artifacts() { return delegate.artifacts(); }
        @Override public Iterable<String> neighborsOut(String id) { return delegate.neighborsOut(id); }
        @Override public Iterable<String> neighborsIn(String id) { return delegate.neighborsIn(id); }
        @Override public Iterable<Link> linksFrom(String id) { return delegate.linksFrom(id); }
        @Override public Iterable<Link> linksTo(String id) { return delegate.linksTo(id); }
        @Override public Iterable<Link> linksUnboundedScan() { return delegate.linksUnboundedScan(); }
        @Override public List<Link> droppedLinks() { return delegate.droppedLinks(); }
        @Override public boolean hasDroppedLinkCapture() { return delegate.hasDroppedLinkCapture(); }
        @Override public boolean holdsLinkField(String key) { return delegate.holdsLinkField(key); }
    }
}
