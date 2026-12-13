package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;

/**
 * Feature 086: the {@code fix-context} CLI command — deterministic, no-LLM, evidence-backed change-context
 * for ONE java.method. Calls the SHARED fix-context service (the same path the MCP {@code assemble_fix_context}
 * tool uses), so the two surfaces reflect the same bounded packet. Renders the subject + callers/callees (each
 * with its confidence band AND resolution strategy) + coverage summary + likely/do-not-touch files +
 * uncertainty scalars, or the not-indexed / unsupported-kind message.
 */
public record FixContextCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  fix-context <artifact-id> [--project-root <dir>]\n"
                + "      Deterministic, no-LLM, evidence-backed change-context for ONE java.method (subject + "
                + "callers/callees with confidence + resolutionStrategy, covering tests, likely/do-not-touch "
                + "files, uncertainty counts). v1 supports java.method only.";
    }

    /** Renders the bounded fix-context packet for the terminal. */
    public String render(FixContextPacket packet) {
        StringBuilder out = new StringBuilder();
        if (FixContextPacket.STATUS_NOT_INDEXED.equals(packet.status())) {
            out.append("fix-context: ").append(packet.status())
                    .append(" (no project is bound/indexed, or the subject is unknown; run `index` first)\n");
            return out.toString();
        }
        if (FixContextPacket.STATUS_UNSUPPORTED_KIND.equals(packet.status())) {
            out.append("fix-context: ").append(packet.status())
                    .append(" (").append(packet.recoveryHint()).append(")\n");
            return out.toString();
        }

        FixContextPacket.Subject subject = packet.subject();
        out.append("fix-context for ").append(subject.id()).append(":\n");
        out.append("  subject: ").append(subject.qualifiedName())
                .append(" [").append(subject.confidence()).append("] ")
                .append(subject.sourcePath());
        if (subject.lineStart() != null) {
            out.append(':').append(subject.lineStart());
        }
        out.append('\n');
        out.append("  containingType: ")
                .append(subject.containingTypeId() == null ? "(none)" : subject.containingTypeId())
                .append('\n');

        renderNeighbors(out, "callers", packet.callers());
        renderNeighbors(out, "callees", packet.callees());

        // Feature 168 (C2 re-baseline): the reconciled testView REPLACES the legacy coverage/coverageGap block
        // (recommend_tests 152 tiers are the single test authority). The reconciled coverageGap counts ONLY
        // call-evidence (naming-only is not real coverage).
        renderTestView(out, packet);

        renderFiles(out, "likelyChangeFiles", packet.likelyChangeFiles());
        renderFiles(out, "doNotTouchFiles", packet.doNotTouchFiles());

        // Feature 167 (C-1/FR-016): the SHARED full uncertainty block — rendered consistently with the MCP
        // payload (per-surface served goldens; NOT byte-identical). Absent on a non-ok packet (null there).
        UncertaintyRenderer.render(out, packet.uncertaintyBlock());

        renderRisk(out, packet.risk());

        // Feature 166 (FR-014/FR-017): the negativeConstraints block — rendered identically to the MCP payload;
        // absent on a non-ok packet (the read model leaves it null there).
        NegativeConstraintsRenderer.render(out, packet.negativeConstraints());

        // Feature 155 (FR-015/FR-021): the standalone crossModule signal, rendered identically to the MCP payload.
        FixContextPacket.CrossModule cm = packet.crossModule();
        if (cm != null) {
            out.append("  crossModule: subjectModule=").append(cm.subjectModule())
                    .append(", callers=").append(cm.crossModuleCallerCount())
                    .append(", callees=").append(cm.crossModuleCalleeCount())
                    .append(", modules=").append(cm.modules()).append('\n');
        }

        // Feature 156 (FR-014): the section-keyed packingEvidence — rendered ONLY on truncation, identically to
        // the MCP payload (FR-014 parity; PackingEvidenceRenderer is the shared formatter).
        if (packet.packingEvidence() != null && !packet.packingEvidence().isEmpty()) {
            packet.packingEvidence().forEach((section, ev) ->
                    PackingEvidenceRenderer.render(out, "  packingEvidence[" + section + "]", ev));
        }

        // Feature 168 — the ChangePacket superset surfaces (rendered identically in field VALUE to the MCP
        // payload; per-surface goldens, not byte-identical text — the D9 parity model).
        renderTierMembership(out, packet);
        renderOmitted(out, packet);
        renderNextSteps(out, packet);
        return out.toString();
    }

    /** Feature 168: the reconciled test view (recommend_tests tiers + verbatim caveat). */
    private static void renderTestView(StringBuilder out, FixContextPacket packet) {
        io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView view = packet.testView();
        if (view == null) {
            return;
        }
        out.append("  testView").append(view.coverageGap() ? " (GAP - no call-evidence tests):\n" : ":\n");
        for (var t : view.directEvidenceTests()) {
            out.append("      ").append(t.testId())
                    .append("  [").append(t.tier() == null ? "?" : t.tier().label())
                    .append(", ").append(t.confidence()).append("] (direct)\n");
        }
        for (var t : view.extendedTests()) {
            out.append("      ").append(t.testId())
                    .append("  [").append(t.tier() == null ? "?" : t.tier().label())
                    .append(", ").append(t.confidence()).append("] (extended)\n");
        }
        for (var g : view.coverageGaps()) {
            out.append("      gap: ").append(g.artifactId()).append(" (").append(g.reason()).append(")\n");
        }
        // Feature 172 (FR-002, Gate-2 CRITICAL-2): the CLI renders the testView itself (NOT via ChangePacketWire),
        // so it SEPARATELY surfaces the per-tier embedded-omitted counts + the one-call follow-up when a tier was
        // trimmed — derived the SAME way the wire computes them (countsByTier(t) minus rendered-in-tier count).
        java.util.Map<String, Integer> embeddedOmitted = embeddedOmittedByTier(view, packet);
        if (!embeddedOmitted.isEmpty()) {
            out.append("      embeddedOmittedByTier: ").append(embeddedOmitted).append('\n');
            out.append("      embeddedFollowup: recommend_tests {artifactIds=[")
                    .append(packet.subject().id()).append("], includeExtended=true}\n");
        }
        out.append("      caveat: ").append(view.caveat()).append('\n');
    }

    /** Feature 172 — per-tier {@code max(0, countsByTier(t) - rendered(t))} (sorted), mirroring the wire compute. */
    private static java.util.Map<String, Integer> embeddedOmittedByTier(
            io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView view, FixContextPacket packet) {
        java.util.Map<String, Integer> rendered = new java.util.TreeMap<>();
        for (var t : view.directEvidenceTests()) {
            if (t.tier() != null) {
                rendered.merge(t.tier().label(), 1, Integer::sum);
            }
        }
        for (var t : view.extendedTests()) {
            if (t.tier() != null) {
                rendered.merge(t.tier().label(), 1, Integer::sum);
            }
        }
        java.util.Map<String, Integer> omitted = new java.util.TreeMap<>();
        view.countsByTier().forEach((tier, count) -> {
            int gap = count - rendered.getOrDefault(tier, 0);
            if (gap > 0) {
                omitted.put(tier, gap);
            }
        });
        return omitted;
    }

    /** Feature 168: which sections survived (tier-ladder order) + the budget scalars. */
    private static void renderTierMembership(StringBuilder out, FixContextPacket packet) {
        out.append("  tierMembership: ").append(packet.tierMembership()).append('\n');
        if (packet.effectiveTokenBudget() != null) {
            out.append("  effectiveTokenBudget: ").append(packet.effectiveTokenBudget()).append('\n');
        }
        if (packet.budgetExceededByMandatory()) {
            out.append("  budgetExceededByMandatory: true\n");
        }
        if (packet.serializedByteSize() != null) {
            out.append("  serializedByteSize: ").append(packet.serializedByteSize()).append('\n');
        }
    }

    /** Feature 168: the honest omission accounting (each with a resumable follow-up). */
    private static void renderOmitted(StringBuilder out, FixContextPacket packet) {
        if (packet.omitted().isEmpty()) {
            return;
        }
        out.append("  omitted:\n");
        for (var o : packet.omitted()) {
            out.append("      ").append(o.section()).append(" (").append(o.omittedCount())
                    .append(" omitted) -> ").append(o.followupTool()).append(' ').append(o.followupArgs());
            if (o.underlyingStatus() != null) {
                out.append(" [").append(o.underlyingStatus()).append(']');
            }
            out.append('\n');
        }
    }

    /** Feature 168: the deterministic rule-derived next steps. */
    private static void renderNextSteps(StringBuilder out, FixContextPacket packet) {
        if (packet.nextSteps().isEmpty()) {
            return;
        }
        out.append("  nextSteps:\n");
        for (var s : packet.nextSteps()) {
            out.append("      ").append(s.tool()).append(' ').append(s.args())
                    .append("  (").append(s.reason()).append(")\n");
        }
    }

    /** Feature 153: render the change-risk block (overall band + dominantAxis + the four sub-scores). */
    private static void renderRisk(StringBuilder out, RiskBlock risk) {
        if (risk == null) {
            return;
        }
        out.append("  risk: overall=").append(risk.overall().band())
                .append(" (").append(risk.overall().score()).append("), dominantAxis=")
                .append(risk.dominantAxis()).append('\n');
        for (SubScore sub : risk.subScores()) {
            out.append("      ").append(sub.name()).append('=').append(sub.score())
                    .append(" [").append(sub.band()).append(']');
            if (!sub.reasons().isEmpty()) {
                out.append(" reasons=").append(sub.reasons());
            }
            if (!sub.missingEvidence().isEmpty()) {
                out.append(" missingEvidence=").append(sub.missingEvidence());
            }
            out.append('\n');
        }
        out.append("      weights=").append(risk.weights()).append('\n');
        if (!risk.configWarnings().isEmpty()) {
            out.append("      configWarnings=").append(risk.configWarnings()).append('\n');
        }
        out.append("      basis: ").append(risk.basis()).append('\n');
    }

    private static void renderNeighbors(StringBuilder out, String label, FixContextPacket.NeighborList list) {
        out.append("  ").append(label)
                .append(truncationSuffix(list.truncated(), list.omittedCount())).append(":\n");
        for (Neighbor neighbor : list.neighbors()) {
            out.append("      ").append(neighbor.targetId())
                    .append("  [").append(neighbor.confidence()).append(", ")
                    .append(neighbor.resolutionStrategy());
            if (neighbor.candidateCount() != null) {
                out.append(", candidates=").append(neighbor.candidateCount());
            }
            out.append(']');
            if (neighbor.interfaceCoverage()) {
                out.append("  (interface - ambiguous implementor)");
            }
            out.append('\n');
        }
        if (list.followupHandle() != null) {
            out.append("      followup: ").append(list.followupHandle()).append('\n');
        }
    }

    private static void renderFiles(StringBuilder out, String label, FixContextPacket.FileList list) {
        out.append("  ").append(label)
                .append(truncationSuffix(list.truncated(), list.omittedCount())).append(":\n");
        for (String path : list.paths()) {
            out.append("      ").append(path).append('\n');
        }
        if (list.followupHandle() != null) {
            out.append("      followup: ").append(list.followupHandle()).append('\n');
        }
    }

    private static String truncationSuffix(boolean truncated, int omittedCount) {
        return truncated ? " [truncated, " + omittedCount + " omitted]" : "";
    }
}
