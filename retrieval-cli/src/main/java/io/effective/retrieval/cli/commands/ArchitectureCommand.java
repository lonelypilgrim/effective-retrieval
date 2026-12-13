package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;

/**
 * Feature 111: the {@code architecture} CLI command — a deterministic, no-LLM one-call architecture
 * orientation. Calls the SHARED architecture-overview service (the same path the MCP {@code get_architecture}
 * tool uses), so the two surfaces reflect the same bounded payload. Renders the totals + top-N tables +
 * anchors, or the not-indexed message.
 */
public record ArchitectureCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  architecture [--project-root <dir>]\n"
                + "      Deterministic, no-LLM one-call architecture overview (totals + top-N kinds/roles/"
                + "roots + entrypoint/persistence/security/top-degree anchors + tests/clusters/uncertainty).";
    }

    /** Renders the bounded overview for the terminal. */
    public String render(ArchitectureOverview overview) {
        StringBuilder out = new StringBuilder();
        if (!overview.indexed()) {
            out.append("architecture: ").append(overview.status())
                    .append(" (no project is bound/indexed; run `index` first)\n");
            return out.toString();
        }
        ArchitectureOverview.Totals totals = overview.totals();
        out.append("architecture overview (deterministic, bounded):\n");
        out.append("  totals: ").append(totals.artifactCount()).append(" artifacts, ")
                .append(totals.graphLinkCount()).append(" graph links; ")
                .append(totals.distinctKinds()).append(" kinds, ")
                .append(totals.distinctLinkTypes()).append(" link types, ")
                .append(totals.distinctRoles()).append(" roles, ")
                .append(totals.distinctRoots()).append(" roots\n");

        renderCounts(out, "kinds", overview.kinds());
        renderCounts(out, "linkTypes", overview.linkTypes());
        renderCounts(out, "roles", overview.roles());

        renderRoots(out, overview.roots());
        renderAnchors(out, "entrypoints", overview.entrypoints());
        renderAnchors(out, "persistence", overview.persistence());
        renderAnchors(out, "security", overview.security());
        renderAnchors(out, "topDegree", overview.topDegree());

        ArchitectureOverview.TestsSummary tests = overview.tests();
        out.append("  tests: ").append(tests.testMethodCount()).append(" methods, ")
                .append(tests.linkedTestCount()).append(" linked");
        // Feature 207 (I-3): the human-facing line renders the honest graphLinkedTestRatio (recall lower
        // bound, NOT execution coverage) and does NOT print a separate coverageRatio line.
        if (tests.graphLinkedTestRatio() != null) {
            out.append(String.format(" (graphLinkedTestRatio %.3f; recall lower bound, NOT execution coverage)",
                    tests.graphLinkedTestRatio()));
        }
        out.append('\n');

        ArchitectureOverview.ClustersSummary clusters = overview.clusters();
        out.append("  clusters: ").append(clusters.clusterCount());
        if (clusters.note() != null) {
            out.append(" (").append(clusters.note()).append(')');
        }
        out.append(truncationSuffix(clusters.truncated(), clusters.omittedCount())).append('\n');
        if (clusters.recommendedAction() != null) {
            out.append("      action: ").append(clusters.recommendedAction()).append('\n');
        }
        for (ArchitectureOverview.ClusterAnchor cluster : clusters.top()) {
            out.append("      ").append(cluster.clusterId()).append(": ")
                    .append(cluster.memberCount()).append(" members\n");
        }

        ArchitectureOverview.UncertaintySummary uncertainty = overview.uncertainty();
        out.append("  uncertainty: ").append(uncertainty.countsBySeverity())
                .append(truncationSuffix(uncertainty.truncated(), uncertainty.omittedCount())).append('\n');
        for (ArchitectureOverview.DiagnosticCodeCount code : uncertainty.codes()) {
            out.append("      ").append(code.code()).append(": ").append(code.count()).append('\n');
        }

        // Feature 155 (FR-013/FR-021): the Maven module spine, rendered identically to the MCP payload data.
        ArchitectureOverview.ModuleSpine modules = overview.modules();
        out.append("  modules: ").append(modules.modules().size())
                .append(truncationSuffix(modules.truncated(), modules.omittedCount())).append('\n');
        for (ArchitectureOverview.ModuleEntry module : modules.modules()) {
            out.append("      ").append(module.modulePath()).append(": ")
                    .append(module.groupId()).append(':').append(module.artifactId())
                    .append(" (").append(module.packaging()).append(") in=")
                    .append(module.dependentCount()).append(" out=")
                    .append(module.internalDependencyCount()).append(" artifacts=")
                    .append(module.artifactCount()).append('\n');
        }
        for (ArchitectureOverview.ModuleEdge edge : modules.edges()) {
            out.append("        ").append(edge.from()).append(" -> ").append(edge.to())
                    .append(' ').append(edge.scopes()).append('\n');
        }

        // Feature 158 (FR-011): the "Scheduled Entrypoints" section, rendered field-by-field to match the
        // MCP payload data (schedule + target + kind, with the truncation summary).
        ArchitectureOverview.ScheduledEntrypoints scheduled = overview.scheduledEntrypoints();
        out.append("  scheduledEntrypoints: ").append(scheduled.entries().size())
                .append(truncationSuffix(scheduled.truncated(), scheduled.omittedCount())).append('\n');
        for (ArchitectureOverview.ScheduledEntry entry : scheduled.entries()) {
            out.append("      ").append(entry.id()).append(" (").append(entry.kind()).append(") ")
                    .append(entry.scheduleKind()).append(' ').append(entry.schedule())
                    .append(" → ").append(entry.target()).append('\n');
        }
        return out.toString();
    }

    private static void renderCounts(StringBuilder out, String label, ArchitectureOverview.CountList list) {
        out.append("  ").append(label)
                .append(truncationSuffix(list.truncated(), list.omittedCount())).append(":\n");
        for (KindCount entry : list.entries()) {
            out.append("      ").append(entry.kind()).append(": ").append(entry.count()).append('\n');
        }
    }

    private static void renderRoots(StringBuilder out, ArchitectureOverview.RootList roots) {
        out.append("  roots").append(truncationSuffix(roots.truncated(), roots.omittedCount())).append(":\n");
        roots.originCounts().forEach((root, count) ->
                out.append("      ").append(root).append(": ").append(count).append('\n'));
    }

    private static void renderAnchors(StringBuilder out, String label, ArchitectureOverview.AnchorList list) {
        out.append("  ").append(label)
                .append(truncationSuffix(list.truncated(), list.omittedCount())).append(":\n");
        for (ArchitectureAnchor anchor : list.anchors()) {
            out.append("      ").append(anchor.id()).append(" (degree ").append(anchor.degree());
            if (anchor.role() != null) {
                out.append(", ").append(anchor.role());
            }
            if (anchor.entityCount() != null || anchor.changesetCount() != null) {
                out.append(", entities ").append(anchor.entityCount())
                        .append(", changesets ").append(anchor.changesetCount());
            }
            out.append(")\n");
        }
    }

    private static String truncationSuffix(boolean truncated, int omittedCount) {
        return truncated ? " [truncated, " + omittedCount + " omitted]" : "";
    }
}
