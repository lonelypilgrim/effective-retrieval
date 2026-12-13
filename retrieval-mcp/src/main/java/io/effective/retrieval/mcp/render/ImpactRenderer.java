package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;

/**
 * Feature 053 D7: renders {@link ImpactResult} to markdown or plain
 * text. Each impacted artifact is rendered with its hop distance, link
 * type, and confidence band derived from the result's responseConfidence.
 */
public final class ImpactRenderer {

    private final ResponseFormat format;

    public ImpactRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(ImpactResult result) {
        if (result == null) return "";
        StringBuilder out = new StringBuilder();
        if (result.origins() != null) {
            out.append("# impact — origins=").append(result.origins().entries().size());
        } else {
            out.append("# impact — origin=").append(result.originArtifactId());
        }
        out.append(" — ").append(result.impacted().size()).append(" hop(s)");
        if (result.freshnessState() != null) {
            out.append(" — freshness=").append(result.freshnessState());
        }
        out.append("\n\n");
        // Feature 512 (FR-009): the subject's own location, only on a resolved subject.
        if (result.originLocation() != null) {
            out.append("origin location: ")
                    .append(io.effective.retrieval.core.api.output.ArtifactRefFactory.displayLocation(
                            result.originLocation()))
                    .append("\n\n");
        }
        if (result.origins() != null) {
            renderOrigins(out, result.origins());
        }
        // Feature 229 (FR-012): the kind breakdown over the FULL impacted set, rendered before the
        // dependents list when present. Omitted entirely on empty paths (null histogram).
        if (result.impactedKindHistogram() != null && !result.impactedKindHistogram().isEmpty()) {
            out.append("## Kind breakdown\n");
            for (io.effective.retrieval.core.api.model.KindCount entry : result.impactedKindHistogram()) {
                out.append("- ").append(entry.kind()).append(": ").append(entry.count()).append('\n');
            }
            out.append('\n');
        }
        if (result.impacted().isEmpty()) {
            boolean budgetExhausted = result.diagnostics().stream()
                    .anyMatch(diagnostic -> "impact.search_budget_exhausted".equals(diagnostic.code()));
            if (budgetExhausted) {
                out.append("No impacted artifacts were verified before the search budget was exhausted.\n\n");
            } else {
                out.append(emoji("🔴", "[NONE]"))
                        // Feature 412 (FR-006): no parameter advice. MCP impact has no link-type filter, and the
                        // diagnostics below carry the remedy that fits this answer (FR-007).
                        .append(" No impacted artifacts found.\n\n");
            }
        } else {
            for (ImpactHop hop : result.impacted()) {
                ConfidenceBand band = ConfidenceBand.fromConfidence(hop.confidence());
                out.append("## ").append(symbol(band)).append(" ")
                        .append(hop.artifactId()).append(" (d=")
                        .append(hop.hopDistance()).append(")\n");
                out.append("- kind: ").append(hop.artifactKind()).append('\n');
                if (hop.name() != null && !hop.name().isBlank()) {
                    out.append("- name: ").append(hop.name()).append('\n');
                }
                if (hop.linkType() != null && !hop.linkType().isBlank()) {
                    out.append("- via: [").append(hop.linkType()).append("]\n");
                }
                if (hop.viaMember() != null) {
                    out.append("- via member: ").append(hop.viaMember()).append('\n');
                }
                if (hop.linkSites() != null) {
                    out.append("- sites: ").append(String.join(", ", hop.linkSites())).append('\n');
                }
                if (hop.linkMembers() != null) {
                    out.append("- members: ").append(String.join(", ", hop.linkMembers())).append('\n');
                }
                // Feature 529 (US1 AS4): the crossed link's declared fields, k=v joined by "; ", a list by ", ".
                if (hop.linkFields() != null) {
                    out.append("- fields: ").append(fieldsLine(hop.linkFields())).append('\n');
                }
                // Feature 531 (FR-005): the origins this row was reached from at its distance.
                if (hop.reachedFrom() != null) {
                    out.append("- reached from: ").append(String.join(", ", hop.reachedFrom())).append('\n');
                }
                out.append("- confidence: ").append(hop.confidence()).append('\n');
                if (hop.sourceLocation() != null && !hop.sourceLocation().isBlank()) {
                    out.append("- source: ").append(hop.sourceLocation()).append('\n');
                }
                out.append('\n');
            }
        }
        if (!result.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (Diagnostic d : result.diagnostics()) {
                out.append("- ").append(d.code()).append(": ").append(d.message()).append('\n');
                // Feature 412 (FR-007): an answer-specific remedy used to reach JSON callers only. The generic
                // placeholder is not one: under a method's honest zero it would say the index is broken.
                if (d.recommendedAction() != null && !d.recommendedAction().isBlank()
                        && !Diagnostic.GENERIC_RECOMMENDED_ACTION.equals(d.recommendedAction())) {
                    out.append("  - remedy: ").append(d.recommendedAction()).append('\n');
                }
            }
            out.append('\n');
        }
        if (result.continuation() != null && result.continuation().cursor() != null
                && !result.continuation().cursor().isBlank()) {
            out.append(followUpHint()).append(" Continue with cursor=")
                    .append(result.continuation().cursor()).append('\n');
        }
        return out.toString();
    }

    /**
     * Feature 531 (D9): the origins section (status, who reached it, the ranges that seeded it) and, in diff mode,
     * the diff section (commits, file counts, unmapped regions with reasons, untracked files, top files).
     */
    private void renderOrigins(StringBuilder out, io.effective.retrieval.core.api.model.ImpactOrigins origins) {
        out.append(heading("Origins"));
        for (io.effective.retrieval.core.api.model.ImpactOrigin origin : origins.entries()) {
            out.append("- ").append(origin.requestedId()).append(" — ").append(origin.status());
            if (origin.resolvedId() != null && !origin.resolvedId().equals(origin.requestedId())) {
                out.append(" → ").append(origin.resolvedId());
            }
            out.append('\n');
            if (origin.reachedBy() != null) {
                out.append("  - reached by: ").append(String.join(", ", origin.reachedBy())).append('\n');
            }
            if (origin.seededBy() != null) {
                java.util.StringJoiner ranges = new java.util.StringJoiner(", ");
                origin.seededBy().forEach(range -> ranges.add(range.path() + " "
                        + lines(range.side(), range.startLine(), range.endLine())));
                out.append("  - seeded by: ").append(ranges);
                if (origin.seededByTotal() != null) {
                    out.append(" (").append(origin.seededByTotal()).append(" in all)");
                }
                out.append('\n');
            }
        }
        out.append('\n');
        io.effective.retrieval.core.api.model.DiffSummary diff = origins.diff();
        if (diff == null) {
            return;
        }
        out.append(heading("Diff"));
        out.append("base ").append(diff.baseCommit()).append(" → ").append(diff.headCommit()).append(" — ")
                .append(diff.changedFiles()).append(" changed, ").append(diff.mappedFiles()).append(" mapped, ")
                .append(diff.unmappedFiles()).append(" unmapped, ").append(diff.untrackedFiles())
                .append(" untracked; ").append(diff.seedCount()).append(" seed(s)\n");
        for (io.effective.retrieval.core.api.model.UnmappedRegion region : diff.unmapped()) {
            out.append("- ").append(region.path());
            if (region.side() != null && region.startLine() != null) {
                out.append(' ').append(lines(region.side(), region.startLine(),
                        region.endLine() == null ? region.startLine() : region.endLine()));
            }
            out.append(" — ").append(region.reason());
            if (region.typeId() != null) {
                out.append(" (").append(region.typeId()).append(')');
            }
            out.append('\n');
        }
        if (diff.unmappedTotal() > diff.unmapped().size()) {
            out.append("- … ").append(diff.unmappedTotal() - diff.unmapped().size()).append(" more unmapped\n");
        }
        if (!diff.unmappedByReason().isEmpty()) {
            java.util.StringJoiner reasons = new java.util.StringJoiner(", ");
            diff.unmappedByReason().forEach((reason, count) -> reasons.add(reason + "=" + count));
            out.append("unmapped by reason: ").append(reasons).append('\n');
        }
        if (!diff.untrackedPaths().isEmpty()) {
            out.append("untracked: ").append(String.join(", ", diff.untrackedPaths())).append('\n');
        }
        if (diff.topFiles() != null) {
            java.util.StringJoiner top = new java.util.StringJoiner(", ");
            diff.topFiles().forEach(file -> top.add(file.path() + " (" + file.seeds() + ")"));
            out.append("top files: ").append(top).append('\n');
        }
        out.append('\n');
    }

    private String heading(String title) {
        return format == ResponseFormat.PLAIN ? title + ":\n" : "## " + title + "\n\n";
    }

    private static String lines(String side, int start, int end) {
        return side + ":" + start + (end == start ? "" : "-" + end);
    }

    /** Feature 529: {@code k=v; k=v} in the declared order; a list value joined by {@code ", "}. */
    private static String fieldsLine(java.util.Map<String, Object> fields) {
        java.util.StringJoiner line = new java.util.StringJoiner("; ");
        fields.forEach((key, value) -> line.add(key + "=" + (value instanceof java.util.List<?> list
                ? String.join(", ", list.stream().map(String::valueOf).toList()) : String.valueOf(value))));
        return line.toString();
    }

    private String symbol(ConfidenceBand band) {
        return format == ResponseFormat.PLAIN ? band.ascii() : band.emoji();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String followUpHint() {
        return format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
    }
}
