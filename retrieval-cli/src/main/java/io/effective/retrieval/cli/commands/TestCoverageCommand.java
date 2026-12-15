package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;

/**
 * Feature 113: the {@code test-coverage} CLI command — deterministic, no-LLM confidence-labeled
 * test→production coverage for ONE artifact. Calls the SHARED coverage service (the same path the MCP
 * {@code get_test_coverage} tool uses), so the two surfaces reflect the same bounded payload. Renders the
 * call-evidence and naming-only entries (each with confidence) + the honesty notes, or the not-indexed
 * message.
 */
public record TestCoverageCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  test-coverage <artifact-id> [--project-root <dir>] [--cursor <token>]\n"
                + "      Deterministic, no-LLM confidence-labeled test->production coverage for ONE artifact "
                + "(test.junit.method => methods it covers; java.method/java.class => covering tests). "
                + "Call-evidence (EXACT/INFERRED) ranks before naming-only (HEURISTIC); naming never "
                + "overrides call-evidence.";
    }

    /** Renders the bounded coverage view for the terminal. */
    public String render(TestCoverageView view) {
        StringBuilder out = new StringBuilder();
        if (!view.indexed() && !view.diagnostics().isEmpty()) {
            return "test-coverage: " + view.status() + " " + view.diagnostics().getFirst().message() + "\n";
        }
        if (!view.indexed()) {
            out.append("test-coverage: ").append(view.status())
                    .append(" (no project is bound/indexed, or the subject is unknown; run `index` first)\n");
            return out.toString();
        }
        out.append("test coverage for ").append(view.subjectId())
                .append(" (").append(view.direction()).append(')')
                .append(truncationSuffix(view.truncated(), view.omittedCount())).append(":\n");

        out.append("  call-evidence:\n");
        boolean anyCall = false;
        for (CoverageEntry entry : view.entries()) {
            if (TestCoverageView.EVIDENCE_CALL.equals(entry.evidence())) {
                anyCall = true;
                out.append("      ").append(entry.targetId())
                        .append("  [").append(entry.confidence()).append(']');
                if (entry.interfaceCoverage()) {
                    out.append("  (interface — ambiguous implementor)");
                }
                out.append('\n');
            }
        }
        if (!anyCall) {
            out.append("      (none)\n");
        }

        out.append("  naming-only:\n");
        boolean anyNaming = false;
        for (CoverageEntry entry : view.entries()) {
            if (TestCoverageView.EVIDENCE_NAMING.equals(entry.evidence())) {
                anyNaming = true;
                out.append("      ").append(entry.targetId())
                        .append("  [").append(entry.confidence()).append("]\n");
            }
        }
        if (!anyNaming) {
            out.append("      (none)\n");
        }

        TestCoverageView.Notes notes = view.notes();
        out.append("  notes: callEvidence=").append(notes.callEvidenceCount())
                .append(", namingOnly=").append(notes.namingOnlyCount())
                .append(", interfaceAmbiguity=").append(notes.interfaceAmbiguityCount())
                .append(", droppedRedundantNaming=").append(notes.droppedRedundantNaming()).append('\n');
        if (view.pageInfo() != null && view.pageInfo().cursor() != null) {
            out.append("  Continue with the same subject and project using --cursor ")
                    .append(view.pageInfo().cursor()).append('\n');
        } else if (view.followupHandle() != null) {
            out.append("  followup: ").append(view.followupHandle()).append('\n');
        }
        // Feature 156 (FR-014): the single packingEvidence block on truncation — same fields as the MCP payload.
        PackingEvidenceRenderer.render(out, "  packingEvidence", view.packingEvidence());
        // Feature 230 (FR-018): the additive coverageSummary orientation block — rendered after the existing
        // sections, ONLY on a non-empty result (the view leaves it null on empty, mirroring the MCP payload).
        renderCoverageSummary(out, view.coverageSummary());
        return out.toString();
    }

    private static void renderCoverageSummary(StringBuilder out, TestCoverageView.CoverageSummary summary) {
        if (summary == null) {
            return;
        }
        out.append("  coverageSummary: total=").append(summary.total()).append('\n');
        out.append("    byContainer (top ").append(summary.byContainer().size()).append(" of ")
                .append(summary.distinctContainerCount()).append(", omitted ")
                .append(summary.byContainerOmittedCount()).append("):\n");
        for (TestCoverageView.ContainerCount cc : summary.byContainer()) {
            out.append("      ").append(cc.container()).append("  (").append(cc.count()).append(")\n");
        }
        out.append("    topEntries:\n");
        for (TestCoverageView.TopEntry te : summary.topEntries()) {
            out.append("      ").append(te.targetId()).append("  [").append(te.evidence()).append(", ")
                    .append(te.confidence()).append("]\n");
        }
    }

    private static String truncationSuffix(boolean truncated, int omittedCount) {
        return truncated ? " [truncated, " + omittedCount + " omitted]" : "";
    }
}
