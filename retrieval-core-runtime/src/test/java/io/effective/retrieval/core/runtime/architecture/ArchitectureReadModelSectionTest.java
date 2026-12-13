package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 111 — per-section depth coverage of {@link ArchitectureReadModel}: the security section, the
 * degree tie-break, the link-type single-count rule, the manifest-vs-fallback kind-count equality, the
 * generation mapping, and the throwing-double guard itself. These are DISTINCT behaviors with exact
 * assertions (no duplication of the golden in {@link ArchitectureReadModelTest}).
 */
class ArchitectureReadModelSectionTest {

    private final ArchitectureReadModel model = new ArchitectureReadModel();

    // ===== security anchors (non-empty) =====

    @Test
    void securityAnchorsAreTheSecurityRuleArtifactsByDegreeDescThenIdAsc() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("security.rule:b", "security.rule", "ruleB", ArchitecturalRole.SECURITY)
                .add("security.rule:a", "security.rule", "ruleA", ArchitecturalRole.SECURITY)
                .add("java.class:Svc", "java.class", "Svc", null)
                // ruleB has degree 2 (one out + one in); ruleA degree 1.
                .link("security.rule:b", "java.class:Svc", "guards")
                .link("java.class:Svc", "security.rule:b", "configured_as")
                .link("security.rule:a", "java.class:Svc", "guards")
                .buildNoUnboundedScan();

        List<ArchitectureAnchor> security = model.overview(snapshot, null, null).security().anchors();

        assertThat(security).extracting(ArchitectureAnchor::id)
                .containsExactly("security.rule:b", "security.rule:a");
        assertThat(security.get(0).degree()).isEqualTo(2L);
        assertThat(security.get(0).kind()).isEqualTo("security.rule");
        assertThat(security.get(1).degree()).isEqualTo(1L);
    }

    // ===== degree tie-break: equal degree -> id asc =====

    @Test
    void anchorsWithEqualDegreeAreOrderedByIdAscending() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:Zeta", "java.class", "Zeta", ArchitecturalRole.CONTROLLER)
                .add("java.class:Alpha", "java.class", "Alpha", ArchitecturalRole.CONTROLLER)
                .add("java.class:Mid", "java.class", "Mid", ArchitecturalRole.CONTROLLER)
                // all three have degree 1 (one outgoing link each to a shared sink).
                .add("java.class:Sink", "java.class", "Sink", null)
                .link("java.class:Zeta", "java.class:Sink", "calls")
                .link("java.class:Alpha", "java.class:Sink", "calls")
                .link("java.class:Mid", "java.class:Sink", "calls")
                .buildNoUnboundedScan();

        List<ArchitectureAnchor> entrypoints = model.overview(snapshot, null, null).entrypoints().anchors();

        assertThat(entrypoints).extracting(ArchitectureAnchor::id)
                .containsExactly("java.class:Alpha", "java.class:Mid", "java.class:Zeta");
        assertThat(entrypoints).extracting(ArchitectureAnchor::degree).containsOnly(1L);
    }

    // ===== link-type single-count rule (linksFrom only, not double via linksTo) =====

    @Test
    void linkTypesAreCountedOncePerLinkNotDoubledByIncomingSide() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .add("java.class:B", "java.class", "B", null)
                .add("java.class:C", "java.class", "C", null)
                .link("java.class:A", "java.class:B", "calls")
                .link("java.class:B", "java.class:C", "calls")
                .buildNoUnboundedScan();

        // Two distinct "calls" links. If counted via linksTo as well, the count would be 4.
        assertThat(model.overview(snapshot, null, null).linkTypes().entries())
                .containsExactly(new KindCount("calls", 2));
    }

    // ===== manifest kindCounts vs artifact-scan fallback equality =====

    @Test
    void kindsFromTheManifestEqualTheArtifactScanFallbackWhenManifestIsAbsent() {
        ArchitectureFixtures.Builder builder = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .add("java.class:B", "java.class", "B", null)
                .add("db.table:t", "db.table", "t", null);
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        // With the manifest's pre-materialized kindCounts.
        IndexingManifest manifest = ArchitectureFixtures.manifest(3,
                Map.of("java.class", 2, "db.table", 1), Map.of());
        List<KindCount> withManifest = model.overview(snapshot, manifest, null).kinds().entries();

        // Without a manifest → the aggregator falls back to counting kinds over artifacts().
        List<KindCount> fallback = model.overview(snapshot, null, null).kinds().entries();

        assertThat(withManifest).containsExactly(
                new KindCount("java.class", 2), new KindCount("db.table", 1));
        assertThat(fallback).isEqualTo(withManifest);
    }

    // ===== generation mapping =====

    @Test
    void generationIsMappedFromTheManifestGenerationIdAndCompletedAt() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        IndexingManifest manifest = ArchitectureFixtures.manifest(1, Map.of("java.class", 1), Map.of());

        ArchitectureOverview.Generation generation = model.overview(snapshot, manifest, null).generation();

        assertThat(generation).isNotNull();
        assertThat(generation.generationId()).isEqualTo(ArchitectureFixtures.GEN);
        assertThat(generation.completedAt()).isEqualTo("2026-06-02T00:00:00Z");
    }

    @Test
    void generationIsNullWhenNoManifestIsAvailable() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        assertThat(model.overview(snapshot, null, null).generation()).isNull();
    }

    // ===== the throwing double itself (proves the FR-012 guard works) =====

    @Test
    void theNoUnboundedScanDoubleThrowsIfLinksUnboundedScanIsEverCalled() {
        GraphSnapshot guarded = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();

        assertThatThrownBy(guarded::linksUnboundedScan)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("linksUnboundedScan");
    }

    @Test
    void persistenceAnchorEntityAndChangesetCountsOnlyCountTheirOwnLinkTypes() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("db.table:t", "db.table", "t", null)
                .add("jpa.entity:E1", "jpa.entity", "E1", null)
                .add("jpa.entity:E2", "jpa.entity", "E2", null)
                .add("liquibase.changeset:c", "liquibase.changeset", "c", null)
                .add("java.class:Reader", "java.class", "Reader", null)
                // 2 maps_to (entities), 1 changeset.creates_table, 1 unrelated 'reads' (must NOT be counted).
                .link("jpa.entity:E1", "db.table:t", "maps_to")
                .link("jpa.entity:E2", "db.table:t", "maps_to")
                .link("liquibase.changeset:c", "db.table:t", "changeset.creates_table")
                .link("java.class:Reader", "db.table:t", "reads")
                .buildNoUnboundedScan();

        ArchitectureAnchor table = model.overview(snapshot, null, null).persistence().anchors().get(0);
        assertThat(table.entityCount()).isEqualTo(2);
        assertThat(table.changesetCount()).isEqualTo(1);
        // degree counts ALL incident links (4 incoming here).
        assertThat(table.degree()).isEqualTo(4L);
    }

    @Test
    void uncertaintyHistogramCountsBySeverityAndOrdersCodesByCountDescThenCodeAsc() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        IndexingManifest manifest = new IndexingManifest(ArchitectureFixtures.GEN, 1,
                Map.of("java.class", 1), List.of(),
                List.of(
                        diag("b.code", io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO),
                        diag("a.code", io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN),
                        diag("a.code", io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN),
                        diag("b.code", io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO),
                        diag("c.code", io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR)),
                List.of(), "2026-06-02T00:00:00Z", Map.of(), Map.of());

        ArchitectureOverview.UncertaintySummary uncertainty =
                model.overview(snapshot, manifest, null).uncertainty();

        assertThat(uncertainty.countsBySeverity())
                .containsExactlyInAnyOrderEntriesOf(Map.of("INFO", 2, "WARN", 2, "ERROR", 1));
        // a.code(2) and b.code(2) tie on count → code asc (a before b); c.code(1) last.
        assertThat(uncertainty.codes()).extracting(
                io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount::code)
                .containsExactly("a.code", "b.code", "c.code");
    }

    @Test
    void rootsKeepTheHighestCountEntriesAndTieBreakByPathAscending() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        // Two roots tie at count 2 → path asc; one root has count 5 (must lead).
        IndexingManifest manifest = ArchitectureFixtures.manifest(1, Map.of("java.class", 1),
                new java.util.LinkedHashMap<>(Map.of("z-root", 2, "a-root", 2, "lead", 5)));

        ArchitectureOverview.RootList roots = model.overview(snapshot, manifest, null).roots();

        assertThat(roots.originCounts()).containsExactly(
                Map.entry("lead", 5), Map.entry("a-root", 2), Map.entry("z-root", 2));
        assertThat(roots.truncated()).isFalse();
    }

    @Test
    void presentClusterServiceUnderTheCapYieldsAFullOrderedSummaryWithNoTruncation() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        var clusters = List.of(
                cluster("cluster-b", "labelB", 3),
                cluster("cluster-a", "labelA", 5),
                cluster("cluster-c", "labelC", 5));
        var service = new io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService(
                clusters, List.of(), false,
                io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService.Mode.UNRESTRICTED);

        ArchitectureOverview.ClustersSummary summary = model.overview(snapshot, null, service).clusters();

        assertThat(summary.clusterCount()).isEqualTo(3);
        assertThat(summary.truncated()).isFalse();
        assertThat(summary.note()).isNull();
        // memberCount desc, then clusterId asc on the 5-member tie (cluster-a before cluster-c).
        assertThat(summary.top()).extracting(
                io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor::clusterId)
                .containsExactly("cluster-a", "cluster-c", "cluster-b");
        assertThat(summary.top().get(0).label()).isEqualTo("labelA");
        assertThat(summary.top().get(0).memberCount()).isEqualTo(5);
    }

    private static io.effective.retrieval.cluster.api.ClusterRecord cluster(String id, String label, int members) {
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < members; i++) {
            ids.add(id + "-m" + i);
        }
        return new io.effective.retrieval.cluster.api.ClusterRecord(id, id, label, ids, List.of(), List.of(),
                Map.of("java.class", members), List.of(), List.of(), List.of(), List.of(), List.of(),
                "hash-" + id, ArchitectureFixtures.GEN, List.of());
    }

    private static io.effective.retrieval.core.api.model.Diagnostic diag(String code,
            io.effective.retrieval.core.api.model.DiagnosticSeverity severity) {
        return new io.effective.retrieval.core.api.model.Diagnostic(code, severity, "msg", List.of(), null,
                List.of(), "action", ArchitectureFixtures.GEN, "test");
    }

    @Test
    void rolesUseTheArchitecturalRoleFieldAndCoalesceBlankToUnknown() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add(ArchitectureFixtures.artifact("java.class:A", "java.class", "A", "  "))   // blank role
                .add("java.class:B", "java.class", "B", ArchitecturalRole.REPOSITORY)
                .buildNoUnboundedScan();

        assertThat(model.overview(snapshot, null, null).roles().entries())
                .containsExactly(new KindCount(ArchitecturalRole.REPOSITORY, 1),
                        new KindCount(ArchitecturalRole.UNKNOWN, 1));
    }
}
