package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;

/**
 * Feature 152: the {@code recommend-tests} CLI command — deterministic, no-LLM, evidence-backed change-set
 * test recommender. Calls the SHARED recommend-tests service (the same path the MCP {@code recommend_tests}
 * tool uses), so the two surfaces reflect the same bounded result. Renders the two test partitions
 * (tier/confidence/coversArtifacts/run hints), the coverageGaps, and the mandatory caveat, or the
 * not-indexed / validation-error message.
 */
public record RecommendTestsCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  recommend-tests <artifact-id> [<artifact-id> ...] [--no-extended] "
                + "[--max-tests-per-tier <n>] [--project-root <dir>]\n"
                + "      Change-set test recommender: which existing tests verify the changed code "
                + "(call-evidence/class-naming/impact-radius tiers + run commands). Gaps are first-class; "
                + "absence of a test means no link was found, NEVER that no test exists.";
    }

    /** Renders the bounded recommendation result for the terminal. */
    public String render(RecommendTestsResult result) {
        StringBuilder out = new StringBuilder();
        if (!RecommendTestsResult.STATUS_OK.equals(result.status())) {
            out.append("recommend-tests: ").append(result.status())
                    .append(" (").append(result.recoveryHint()).append(")\n");
            if (RecommendTestsResult.STATUS_DELIVERY_REFUSED.equals(result.status())) {
                renderDelivery(out, result);
                out.append("  caveat: ").append(result.caveat()).append('\n');
            }
            return out.toString();
        }

        out.append("recommend-tests for ").append(result.changeSet()).append(":\n");
        renderTier(out, "directEvidenceTests", result.directEvidenceTests());
        renderTier(out, "extendedTests", result.extendedTests());

        if (!result.coverageGaps().isEmpty()) {
            out.append("  coverageGaps (").append(result.coverageGaps().size()).append("):\n");
            for (CoverageGap g : result.coverageGaps()) {
                out.append("      [").append(g.reason()).append("] ").append(g.artifactId()).append('\n');
            }
        }
        if (result.truncated() || result.radiusTruncated()) {
            out.append("  truncated: output-omitted=").append(result.omittedCount())
                    .append(", radius-omitted=").append(result.radiusOmittedCount());
            if (result.followupHandle() != null) {
                out.append(", diagnostic locator=").append(result.followupHandle());
            }
            out.append('\n');
        }
        renderDelivery(out, result);
        out.append("  caveat: ").append(result.caveat()).append('\n');
        // Feature 156 (FR-014): the single packingEvidence block on truncation — same fields as the MCP payload.
        PackingEvidenceRenderer.render(out, "  packingEvidence", result.packingEvidence());
        return out.toString();
    }

    private static void renderDelivery(StringBuilder out, RecommendTestsResult result) {
        RecommendTestsResult.Delivery d = result.delivery();
        if (d == null) return;
        out.append("  delivery: ").append(d.reason()).append('\n');
        out.append("    materialized=").append(known(d.materializedTests())).append(", returned=").append(known(d.returnedTests()))
                .append(", byte-omitted=").append(known(d.byteOmittedCount())).append(", cap-omitted=").append(known(d.capOmittedCount()))
                .append(", radius-omitted=").append(d.omittedFields().contains("radiusOmittedCount") ? "unknown" : result.radiusOmittedCount()).append('\n');
        out.append("    known tiers=").append(d.omittedFields().contains("knownCountsByTier") ? "unknown" : new java.util.TreeMap<>(d.knownCountsByTier()))
                .append(", coverage gaps=").append(known(d.coverageGapCount())).append(", recall diagnostics=")
                .append(known(d.recallDiagnosticCount())).append('\n');
        if (!d.omittedFields().isEmpty()) out.append("    omitted fields: ").append(d.omittedFields()).append('\n');
    }
    private static String known(Integer value) { return value == null ? "unknown" : value.toString(); }

    private static void renderTier(StringBuilder out, String label, java.util.List<RecommendedTest> tests) {
        out.append("  ").append(label).append(" (").append(tests.size()).append("):\n");
        for (RecommendedTest t : tests) {
            out.append("      [").append(t.tier() == null ? "?" : t.tier().label()).append("] ")
                    .append(t.selector() == null ? t.testId() : t.selector())
                    .append("  (").append(t.confidence()).append(')');
            if (t.command() != null) {
                out.append("  ").append(t.command());
            }
            out.append('\n');
            out.append("          covers: ");
            for (int i = 0; i < t.coversArtifacts().size(); i++) {
                CoversEntry e = t.coversArtifacts().get(i);
                if (i > 0) {
                    out.append(", ");
                }
                out.append(e.artifactId()).append('@').append(e.tier() == null ? "?" : e.tier().label());
            }
            out.append('\n');
        }
    }
}
