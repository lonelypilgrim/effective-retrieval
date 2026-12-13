package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount;
import io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 — golden + degenerate behavior of the pure {@link ArchitectureReadModel} aggregator over
 * constructed {@link GraphSnapshot} + {@link IndexingManifest} inputs (no I/O). Exact assertions on every
 * section, ordering, tie-break, and the not-indexed/absence/divide-by-zero guards (T003–T009).
 */
class ArchitectureReadModelTest {

    private final ArchitectureReadModel model = new ArchitectureReadModel();

    // ===== T003: totals + kinds + linkTypes + roles golden =====

    @Test
    void totalsKindsLinkTypesRolesAreExactWithDescendingCountThenNameAscOrdering() {
        // Adversarial insertion order: not pre-sorted by kind/role/count.
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:B", "java.class", "B", ArchitecturalRole.SERVICE)
                .add("db.table:t1", "db.table", "t1", null)               // absent role -> role.unknown
                .add("java.class:A", "java.class", "A", ArchitecturalRole.SERVICE)
                .add("java.method:m1", "java.method", "m1", ArchitecturalRole.SERVICE)
                .add("java.class:C", "java.class", "C", ArchitecturalRole.CONTROLLER)
                .link("java.class:A", "java.method:m1", "declares")
                .link("java.class:B", "java.method:m1", "calls")
                .link("java.class:C", "java.class:A", "calls")
                .buildNoUnboundedScan();
        IndexingManifest manifest = ArchitectureFixtures.manifest(5,
                Map.of("java.class", 3, "java.method", 1, "db.table", 1),
                Map.of("src/main/java", 4, "db", 1));

        ArchitectureOverview overview = model.overview(snapshot, manifest, null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.totals().artifactCount()).isEqualTo(5L);
        assertThat(overview.totals().graphLinkCount()).isEqualTo(3L);
        assertThat(overview.totals().distinctKinds()).isEqualTo(3);
        assertThat(overview.totals().distinctLinkTypes()).isEqualTo(2);   // calls, declares
        assertThat(overview.totals().distinctRoles()).isEqualTo(3);       // service, controller, unknown
        assertThat(overview.totals().distinctRoots()).isEqualTo(2);

        // kinds: java.class(3) > java.method(1)=db.table(1), tie-break name asc -> db.table before java.method
        assertThat(overview.kinds().entries()).containsExactly(
                new KindCount("java.class", 3),
                new KindCount("db.table", 1),
                new KindCount("java.method", 1));
        assertThat(overview.kinds().truncated()).isFalse();
        assertThat(overview.kinds().omittedCount()).isZero();

        // linkTypes: counted once per link via linksFrom. calls(2) > declares(1).
        assertThat(overview.linkTypes().entries()).containsExactly(
                new KindCount("calls", 2),
                new KindCount("declares", 1));

        // roles: role.service(3) > role.controller(1)=role.unknown(1), tie-break name asc.
        assertThat(overview.roles().entries()).containsExactly(
                new KindCount(ArchitecturalRole.SERVICE, 3),
                new KindCount(ArchitecturalRole.CONTROLLER, 1),
                new KindCount(ArchitecturalRole.UNKNOWN, 1));
    }

    @Test
    void distinctLinkTypesCountsOnlyTwoTypesInThePriorFixture() {
        // Guards the comment above: there are exactly 2 distinct link TYPES (calls, declares).
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .add("java.class:C", "java.class", "C", null)
                .add("java.method:m1", "java.method", "m1", null)
                .link("java.class:A", "java.method:m1", "declares")
                .link("java.class:C", "java.class:A", "calls")
                .buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);
        assertThat(overview.totals().distinctLinkTypes()).isEqualTo(2);
    }

    // ===== T004: entrypoints + persistence + topDegree anchors golden =====

    @Test
    void entrypointPersistenceTopDegreeAnchorsAreExactWithDegreeAndCounts() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:Ctrl", "java.class", "Ctrl", ArchitecturalRole.CONTROLLER)
                .add("java.class:Entry", "java.class", "Entry", ArchitecturalRole.ENTRY)
                .add("java.class:Svc", "java.class", "Svc", ArchitecturalRole.SERVICE)
                .add("db.table:orders", "db.table", "orders", null)
                .add("jpa.entity:Order", "jpa.entity", "Order", null)
                .add("liquibase.changeset:cs1", "liquibase.changeset", "cs1", null)
                // Ctrl: degree 3 (2 out + 1 in). Entry: degree 1.
                .link("java.class:Ctrl", "java.class:Svc", "calls")
                .link("java.class:Ctrl", "db.table:orders", "reads")
                .link("java.class:Entry", "java.class:Ctrl", "calls")
                // orders table: 1 incoming maps_to + 1 incoming changeset.creates_table.
                .link("jpa.entity:Order", "db.table:orders", "maps_to")
                .link("liquibase.changeset:cs1", "db.table:orders", "changeset.creates_table")
                .buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        // entrypoints: Ctrl(degree 3) before Entry(degree 1).
        List<ArchitectureAnchor> entrypoints = overview.entrypoints().anchors();
        assertThat(entrypoints).hasSize(2);
        assertThat(entrypoints.get(0).id()).isEqualTo("java.class:Ctrl");
        assertThat(entrypoints.get(0).role()).isEqualTo(ArchitecturalRole.CONTROLLER);
        assertThat(entrypoints.get(0).degree()).isEqualTo(3L);
        assertThat(entrypoints.get(1).id()).isEqualTo("java.class:Entry");
        assertThat(entrypoints.get(1).role()).isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(entrypoints.get(1).degree()).isEqualTo(1L);

        // persistence: orders has degree 3 (1 reads-in + 1 maps_to-in + 1 changeset-in).
        List<ArchitectureAnchor> persistence = overview.persistence().anchors();
        assertThat(persistence).hasSize(1);
        ArchitectureAnchor orders = persistence.get(0);
        assertThat(orders.id()).isEqualTo("db.table:orders");
        assertThat(orders.entityCount()).isEqualTo(1);
        assertThat(orders.changesetCount()).isEqualTo(1);
        assertThat(orders.degree()).isEqualTo(3L);

        // topDegree: highest-degree artifacts overall, degree desc, id asc.
        List<ArchitectureAnchor> top = overview.topDegree().anchors();
        assertThat(top.get(0).id()).isEqualTo("db.table:orders"); // degree 3 (id asc vs Ctrl=3): db.table < java.class
        assertThat(top.get(0).degree()).isEqualTo(3L);
        assertThat(top.get(1).id()).isEqualTo("java.class:Ctrl");
        assertThat(top.get(1).degree()).isEqualTo(3L);
    }

    // ===== T005: tests + uncertainty + roots golden, plus zero-tests guard =====

    @Test
    void testsUncertaintyRootsAreExactAndCoverageRatioIsLinkedOverTotal() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("test.junit.method:t1", "test.junit.method", "t1", null)
                .add("test.junit.method:t2", "test.junit.method", "t2", null)
                .add("test.junit.method:t3", "test.junit.method", "t3", null)
                .add("java.method:prod", "java.method", "prod", null)
                .link("test.junit.method:t1", "java.method:prod", "tests")
                .link("test.junit.method:t2", "java.method:prod", "tests")
                .buildNoUnboundedScan();
        IndexingManifest manifest = new IndexingManifest(ArchitectureFixtures.GEN, 4,
                Map.of("test.junit.method", 3, "java.method", 1),
                List.of(),
                List.of(
                        diag("tests.production_target_unresolved", DiagnosticSeverity.WARN),
                        diag("tests.production_target_unresolved", DiagnosticSeverity.WARN),
                        diag("java.parse_failure", DiagnosticSeverity.ERROR)),
                List.of(),
                "2026-06-02T00:00:00Z",
                Map.of("src/test/java", 3, "src/main/java", 1),
                Map.of());

        ArchitectureOverview overview = model.overview(snapshot, manifest, null);

        assertThat(overview.tests().testMethodCount()).isEqualTo(3L);
        assertThat(overview.tests().linkedTestCount()).isEqualTo(2L);
        assertThat(overview.tests().coverageRatio()).isEqualTo(2.0 / 3.0);

        // roots: src/test/java(3) > src/main/java(1).
        assertThat(overview.roots().originCounts()).containsExactly(
                Map.entry("src/test/java", 3),
                Map.entry("src/main/java", 1));
        assertThat(overview.totals().distinctRoots()).isEqualTo(2);

        // uncertainty: severity histogram + top codes (count desc, code asc).
        assertThat(overview.uncertainty().countsBySeverity())
                .containsExactlyInAnyOrderEntriesOf(Map.of("WARN", 2, "ERROR", 1));
        assertThat(overview.uncertainty().codes()).containsExactly(
                new DiagnosticCodeCount("tests.production_target_unresolved", 2),
                new DiagnosticCodeCount("java.parse_failure", 1));
    }

    @Test
    void coverageRatioIsNullWhenZeroTestMethods() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        assertThat(overview.tests().testMethodCount()).isZero();
        assertThat(overview.tests().linkedTestCount()).isZero();
        assertThat(overview.tests().coverageRatio()).isNull();
    }

    @Test
    void graphLinkedTestRatioRenamesTheValueAndCoverageRatioIsADeprecatedAlias() {
        // Feature 207 (I-3): the renamed field carries M/N; coverageRatio is the deprecated alias (same value).
        IndexingManifest manifest = new IndexingManifest(ArchitectureFixtures.GEN, 4,
                Map.of("test.junit.method", 3, "java.method", 1),
                List.of(), List.of(), List.of(), "2026-06-02T00:00:00Z",
                Map.of("src/test/java", 3, "src/main/java", 1), Map.of());
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("test.junit.method:t1", "test.junit.method", "t1", null)
                .add("test.junit.method:t2", "test.junit.method", "t2", null)
                .add("test.junit.method:t3", "test.junit.method", "t3", null)
                .add("java.method:prod", "java.method", "prod", null)
                .link("test.junit.method:t1", "java.method:prod", "tests")
                .link("test.junit.method:t2", "java.method:prod", "tests")
                .buildNoUnboundedScan();

        ArchitectureOverview.TestsSummary tests = model.overview(snapshot, manifest, null).tests();

        assertThat(tests.testMethodCount()).isEqualTo(3L);
        assertThat(tests.linkedTestCount()).isEqualTo(2L);
        assertThat(tests.graphLinkedTestRatio()).isEqualTo(2.0 / 3.0);
        assertThat(tests.coverageRatio()).isEqualTo(tests.graphLinkedTestRatio()); // deprecated alias.
    }

    @Test
    void graphLinkedTestRatioAndCoverageRatioAreBothNullOnZeroDenominator() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();

        ArchitectureOverview.TestsSummary tests = model.overview(snapshot, null, null).tests();

        assertThat(tests.graphLinkedTestRatio()).isNull();
        assertThat(tests.coverageRatio()).isNull();
    }

    @Test
    void uncertaintyPrefersPreMaterializedDiagnosticSummariesWhenPresent() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        IndexingManifest manifest = new IndexingManifest(ArchitectureFixtures.GEN, 1,
                Map.of("java.class", 1),
                List.of(),
                List.of(diag("sql.parse_failure", DiagnosticSeverity.WARN)),
                List.of(new DiagnosticSummary("sql.parse_failure", 5, 95, 100)),
                "2026-06-02T00:00:00Z", Map.of(), Map.of());

        ArchitectureOverview overview = model.overview(snapshot, manifest, null);

        // The summary's totalCount (100) wins over the single raw diagnostic.
        assertThat(overview.uncertainty().codes())
                .containsExactly(new DiagnosticCodeCount("sql.parse_failure", 100));
    }

    // ===== T006: plugin-absence = empty, not error =====

    @Test
    void absentPluginsYieldEmptySectionsAndExactZeroPersistenceCountsNoThrow() {
        // db.table present but NO jpa.entity / liquibase.changeset, NO security.rule, NO test methods.
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("db.table:orphan", "db.table", "orphan", null)
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        assertThat(overview.persistence().anchors()).hasSize(1);
        assertThat(overview.persistence().anchors().get(0).entityCount()).isZero();      // exact 0, not null
        assertThat(overview.persistence().anchors().get(0).changesetCount()).isZero();
        assertThat(overview.security().anchors()).isEmpty();
        assertThat(overview.entrypoints().anchors()).isEmpty();
        assertThat(overview.tests().testMethodCount()).isZero();
        // kinds OMIT absent kinds (no fabrication): only the two real kinds.
        assertThat(overview.kinds().entries()).extracting(KindCount::kind)
                .containsExactlyInAnyOrder("db.table", "java.class");
    }

    // ===== T007: clusters as ONE input =====

    @Test
    void nullClusterServiceYieldsClusteringNotIndexedNote() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        assertThat(overview.clusters().clusterCount()).isZero();
        assertThat(overview.clusters().top()).isEmpty();
        assertThat(overview.clusters().note()).isEqualTo(ArchitectureOverview.CLUSTERING_NOT_INDEXED);
        assertThat(overview.clusters().truncated()).isFalse();
    }

    @Test
    void moreThanMaxClustersAreCappedByMemberCountDescThenIdAsc() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        int n = ArchitectureReadModel.MAX_CLUSTERS + 5;
        List<ClusterRecord> clusters = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            // memberCount = i+1 so larger index = more members; ids zero-padded for deterministic asc.
            String id = String.format("cluster-%03d", i);
            clusters.add(new ClusterRecord(id, id, "label-" + i,
                    members(i + 1), List.of(), List.of(), Map.of("java.class", i + 1), List.of(),
                    List.of(), List.of(), List.of(), List.of(), "hash-" + i, ArchitectureFixtures.GEN,
                    List.of()));
        }
        FakeClusterSnapshotService service = new FakeClusterSnapshotService(clusters, List.of(), false,
                FakeClusterSnapshotService.Mode.UNRESTRICTED);

        ArchitectureOverview overview = model.overview(snapshot, null, service);

        assertThat(overview.clusters().clusterCount()).isEqualTo(n);
        assertThat(overview.clusters().top()).hasSize(ArchitectureReadModel.MAX_CLUSTERS);
        assertThat(overview.clusters().truncated()).isTrue();
        assertThat(overview.clusters().omittedCount()).isEqualTo(5);
        // The top entry is the highest-member cluster (index n-1).
        ClusterAnchor first = overview.clusters().top().get(0);
        assertThat(first.memberCount()).isEqualTo(n);
        assertThat(first.clusterId()).isEqualTo(String.format("cluster-%03d", n - 1));
        assertThat(overview.clusters().note()).isNull();
    }

    // ===== T008: not-indexed / empty snapshot =====

    @Test
    void loadedButEmptySnapshotYieldsHonestEmptySuccessNotNotIndexed() {
        // Feature 235 (FR-003) re-baseline: a loaded-but-empty index (snapshot != null, artifactCount() == 0)
        // is an honest empty SUCCESS (191 I-A), NOT not_indexed. All sections are empty (0-row loops), no
        // findings, and the status is ok — no NPE on the empty overview path.
        GraphSnapshot empty = ArchitectureFixtures.builder().buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(empty, null, null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.totals().artifactCount()).isZero();
        assertThat(overview.totals().graphLinkCount()).isZero();
        assertThat(overview.kinds().entries()).isEmpty();
        assertThat(overview.linkTypes().entries()).isEmpty();
        assertThat(overview.roles().entries()).isEmpty();
        assertThat(overview.entrypoints().anchors()).isEmpty();
        assertThat(overview.persistence().anchors()).isEmpty();
        assertThat(overview.topDegree().anchors()).isEmpty();
        assertThat(overview.tests().coverageRatio()).isNull();
    }

    @Test
    void loadedButEmptySnapshotWithManifestPreservesGenerationMetadata() {
        // Feature 235 (FR-004): generation metadata is preserved on the empty-but-present path (not stripped
        // to a not_indexed envelope).
        GraphSnapshot empty = ArchitectureFixtures.builder().buildNoUnboundedScan();
        IndexingManifest manifest = ArchitectureFixtures.manifest(0, Map.of(), Map.of());

        ArchitectureOverview overview = model.overview(empty, manifest, null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.generation().generationId()).isEqualTo(ArchitectureFixtures.GEN);
    }

    @Test
    void nullSnapshotYieldsNotIndexedEnvelope() {
        ArchitectureOverview overview = model.overview(null, null, null);
        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
    }

    // ===== T009: determinism over adversarial order =====

    @Test
    void aggregatorIsDeterministicAcrossTwoRunsOverSameAdversarialInputs() {
        ArchitectureOverview first = model.overview(adversarial(), adversarialManifest(), null);
        ArchitectureOverview second = model.overview(adversarial(), adversarialManifest(), null);
        assertThat(first).isEqualTo(second);
    }

    @Test
    void aggregatorResultIsIndependentOfInsertionOrder() {
        // Two snapshots with the SAME logical content but different insertion orders -> equal overviews.
        GraphSnapshot orderA = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", ArchitecturalRole.CONTROLLER)
                .add("java.class:B", "java.class", "B", ArchitecturalRole.CONTROLLER)
                .link("java.class:A", "java.class:B", "calls")
                .buildNoUnboundedScan();
        GraphSnapshot orderB = ArchitectureFixtures.builder()
                .add("java.class:B", "java.class", "B", ArchitecturalRole.CONTROLLER)
                .add("java.class:A", "java.class", "A", ArchitecturalRole.CONTROLLER)
                .link("java.class:A", "java.class:B", "calls")
                .buildNoUnboundedScan();

        assertThat(model.overview(orderA, null, null)).isEqualTo(model.overview(orderB, null, null));
    }

    private GraphSnapshot adversarial() {
        return ArchitectureFixtures.builder()
                .add("db.table:z", "db.table", "z", null)
                .add("java.class:M", "java.class", "M", ArchitecturalRole.CONTROLLER)
                .add("java.class:A", "java.class", "A", ArchitecturalRole.ENTRY)
                .add("security.rule:r", "security.rule", "r", ArchitecturalRole.SECURITY)
                .link("java.class:M", "db.table:z", "reads")
                .link("java.class:A", "java.class:M", "calls")
                .buildNoUnboundedScan();
    }

    private IndexingManifest adversarialManifest() {
        return ArchitectureFixtures.manifest(4,
                Map.of("db.table", 1, "java.class", 2, "security.rule", 1),
                Map.of("b-root", 2, "a-root", 2));
    }

    private static List<String> members(int n) {
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add("art-" + i);
        }
        return ids;
    }

    private static Diagnostic diag(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "msg", List.of(), null, List.of(), "action",
                ArchitectureFixtures.GEN, "test");
    }
}
