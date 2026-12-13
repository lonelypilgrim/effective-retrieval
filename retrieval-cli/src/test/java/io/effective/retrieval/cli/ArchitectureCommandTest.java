package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ArchitectureCommand;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClustersSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.CountList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Generation;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.RootList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.TestsSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Totals;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.UncertaintySummary;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 — the {@code architecture} CLI command renders the bounded overview returned by the SHARED
 * service: counts + top-N tables + anchors + the not-indexed message (T017). Asserts the rendered content
 * reflects the same payload the MCP tool would emit.
 */
class ArchitectureCommandTest {

    @Test
    void rendersTotalsCountsAnchorsAndCoverageForAnIndexedOverview() {
        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", null, "2026-06-02T00:00:00Z"),
                new Totals(10L, 7L, 2, 1, 1, 1),
                new CountList(List.of(new KindCount("java.class", 5), new KindCount("db.table", 2)), true, 3),
                new CountList(List.of(new KindCount("calls", 4)), false, 0),
                new CountList(List.of(new KindCount("role.controller", 3)), false, 0),
                new RootList(Map.of("src/main/java", 8), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Ctrl", "java.class", "Ctrl",
                        "role.controller", 6L, null, null)), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("db.table:orders", "db.table", "orders",
                        null, 3L, 1, 1)), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Ctrl", "java.class", "Ctrl",
                        null, 6L, null, null)), false, 0),
                new TestsSummary(4L, 2L, 0.5, 0.5),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of("WARN", 2), List.of(new DiagnosticCodeCount("x.code", 2)),
                        false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        String rendered = new ArchitectureCommand().render(overview);

        assertThat(rendered)
                .contains("10 artifacts, 7 graph links")
                .contains("java.class: 5")
                .contains("kinds [truncated, 3 omitted]")
                .contains("java.class:Ctrl (degree 6, role.controller)")
                .contains("db.table:orders (degree 3, entities 1, changesets 1)")
                .contains("4 methods, 2 linked (graphLinkedTestRatio 0.500; recall lower bound, "
                        + "NOT execution coverage)")
                .contains("clusters: 0 (clustering.not_indexed)")
                .contains("x.code: 2");
    }

    @Test
    void rendersTheMavenModuleSpineWithExactLinesAndEdges() {
        // Gate-3 finding G (FR-013/FR-021) — pin the exact rendered module-spine + edge lines (mirroring
        // 150/153 CLI pinning). One reactor with root + api + web (web -> api compile edge).
        ArchitectureOverview.ModuleEntry root = new ArchitectureOverview.ModuleEntry(
                "example", "org.example", "root", "pom", null, true, 0, 0, 1);
        ArchitectureOverview.ModuleEntry api = new ArchitectureOverview.ModuleEntry(
                "example-api", "org.example", "api", "jar", "org.example:example", false, 0, 1, 2);
        ArchitectureOverview.ModuleEntry web = new ArchitectureOverview.ModuleEntry(
                "example-web", "org.example", "web", "jar", "org.example:example", false, 1, 0, 0);
        ArchitectureOverview.ModuleEdge edge = new ArchitectureOverview.ModuleEdge(
                "build.maven.module:org.example:example-web", "build.maven.module:org.example:example-api",
                List.of("compile"));
        ArchitectureOverview.ModuleSpine spine = new ArchitectureOverview.ModuleSpine(
                List.of(root, api, web), List.of(edge), false, 0);

        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", null, null),
                new Totals(3L, 1L, 1, 1, 0, 1),
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new RootList(Map.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new TestsSummary(0L, 0L, null, null),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                spine,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        String rendered = new ArchitectureCommand().render(overview);

        assertThat(rendered)
                .contains("  modules: 3\n")
                .contains("      root: org.example:example (pom) in=0 out=0 artifacts=1\n")
                .contains("      api: org.example:example-api (jar) in=1 out=0 artifacts=2\n")
                .contains("      web: org.example:example-web (jar) in=0 out=1 artifacts=0\n")
                .contains("        build.maven.module:org.example:example-web -> "
                        + "build.maven.module:org.example:example-api [compile]\n");
    }

    @Test
    void rendersRootsSecurityAnchorsTruncationSuffixesAndClusterMembers() {
        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", null, null),
                new Totals(50L, 40L, 3, 2, 2, 5),
                new CountList(List.of(new KindCount("java.class", 5)), false, 0),
                new CountList(List.of(new KindCount("calls", 4)), true, 2),
                new CountList(List.of(new KindCount("role.security", 3)), false, 0),
                new RootList(new java.util.LinkedHashMap<>(Map.of("src/main/java", 8)), true, 4),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("security.rule:auth", "security.rule", "auth",
                        null, 5L, null, null)), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Hub", "java.class", "Hub",
                        null, 9L, null, null)), false, 0),
                new TestsSummary(0L, 0L, null, null),
                new ClustersSummary(2, List.of(
                        new io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor(
                                "cluster-1", "core", 40)),
                        true, 1, null, null),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        String rendered = new ArchitectureCommand().render(overview);

        assertThat(rendered)
                .contains("linkTypes [truncated, 2 omitted]")
                .contains("roots [truncated, 4 omitted]")
                .contains("src/main/java: 8")
                .contains("security.rule:auth (degree 5)")
                .contains("java.class:Hub (degree 9)")
                // zero test methods -> no coverageRatio suffix
                .contains("0 methods, 0 linked")
                .doesNotContain("coverageRatio")
                .contains("clusters: 2 [truncated, 1 omitted]")
                .contains("cluster-1: 40 members");
    }

    @Test
    void rendersTheNotIndexedMessageWhenNothingIsBound() {
        ArchitectureOverview notIndexed = new io.effective.retrieval.core.runtime.architecture
                .ArchitectureReadModel().overview(null, null, null);

        String rendered = new ArchitectureCommand().render(notIndexed);

        assertThat(rendered)
                .contains("architecture.not_indexed")
                .contains("run `index` first");
    }
}
