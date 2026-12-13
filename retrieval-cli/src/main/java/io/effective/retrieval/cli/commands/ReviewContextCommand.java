package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.TargetReview;

/**
 * Feature 212 (RC1a): the {@code review-context} CLI command — deterministic, no-LLM, evidence-backed review
 * packet shaped by a reviewer role. Calls the SHARED service (the same path the MCP
 * {@code assemble_review_context} tool uses), so the two surfaces reflect the same bounded packet. Renders the
 * resolved/unresolved targets, per-target sections (structure, neighborhood, reverse-impact, coverage), and
 * diagnostics, or the honest not-indexed / role-not-available / empty-targets envelope.
 */
public record ReviewContextCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  review-context --role <code-reviewer> --target <ref:kind> [--target ...] "
                + "[--project-root <dir>]\n"
                + "      Deterministic, no-LLM, evidence-backed review packet for one or more targets "
                + "(structure, neighborhood, reverse-impact, coverage with file:line evidence). RC1 supports "
                + "role=code-reviewer.";
    }

    /** Renders the bounded review packet for the terminal. */
    public String render(ReviewPacket packet) {
        StringBuilder out = new StringBuilder();
        out.append("review-context [role=").append(packet.meta().role())
                .append(", freshness=").append(packet.meta().freshness())
                .append(", confidence=").append(packet.meta().responseConfidence()).append("]\n");

        renderTargets(out, "resolved", packet.meta().resolvedTargets());
        renderTargets(out, "unresolved", packet.meta().unresolvedTargets());

        for (TargetReview review : packet.deterministic().targets()) {
            out.append("  target ").append(review.artifactId()).append(":\n");
            renderStructure(out, review.structure());
            renderNeighborhood(out, review);
            renderImpact(out, review);
            renderCoverage(out, review);
            renderSmells(out, review);
            renderArchitecture(out, review);
        }
        renderClaimChecks(out, packet);

        if (packet.meta().truncated()) {
            out.append("  truncated: true (cursor=").append(packet.meta().cursor()).append(")\n");
        }
        renderDiagnostics(out, packet);
        renderAdvisory(out, packet);
        return out.toString();
    }

    private static void renderAdvisory(StringBuilder out, ReviewPacket packet) {
        var a = packet.advisory();
        if (a == null) {
            return;
        }
        out.append("  advisory [").append(a.provenance()).append("] (non-authoritative):\n");
        for (var c : a.comments()) {
            out.append("    [").append(c.grounding()).append("] ").append(c.dimension())
                    .append('/').append(c.severity()).append(": ").append(c.message());
            if (!c.citedIds().isEmpty()) {
                out.append(" {cites ").append(String.join(", ", c.citedIds())).append('}');
            }
            out.append('\n');
        }
        var r = a.verifierReport();
        if (r != null) {
            out.append("    verifier: ").append(r.fullyGrounded()).append('/').append(r.totalComments())
                    .append(" grounded, ").append(r.withUnresolvedIds()).append(" flagged, ")
                    .append(r.rejected()).append(" rejected [").append(r.policy()).append("]\n");
        }
    }

    private static void renderTargets(StringBuilder out, String label, java.util.List<ResolvedTarget> targets) {
        if (targets.isEmpty()) {
            return;
        }
        out.append("  ").append(label).append(":\n");
        for (ResolvedTarget t : targets) {
            out.append("      ").append(t.input().ref()).append(" (").append(t.input().kind().token())
                    .append(") -> ").append(t.resolution());
            if (t.artifactId() != null) {
                out.append(" = ").append(t.artifactId());
            }
            out.append('\n');
            for (Candidate c : t.candidates()) {
                out.append("          candidate: ").append(c.artifactId())
                        .append(" [").append(c.qualifiedName()).append("]\n");
            }
            if (t.candidatesOmitted() > 0) {
                out.append("          (").append(t.candidatesOmitted()).append(" more of ")
                        .append(t.candidatesTotal()).append(")\n");
            }
        }
    }

    private static void renderStructure(StringBuilder out, StructureRef s) {
        if (s == null) {
            return;
        }
        out.append("    structure: ").append(s.qualifiedName()).append(" [").append(s.kind()).append("] ")
                .append(s.sourcePath());
        if (s.sourceLine() != null) {
            out.append(':').append(s.sourceLine());
        }
        out.append('\n');
        for (MemberRef m : s.members()) {
            out.append("        member: ").append(m.name()).append(" [").append(m.kind()).append("]");
            if (m.sourceLine() != null) {
                out.append(" :").append(m.sourceLine());
            }
            out.append('\n');
        }
        if (s.truncated()) {
            out.append("        (").append(s.omittedCount()).append(" members omitted)\n");
        }
    }

    private static void renderNeighborhood(StringBuilder out, TargetReview review) {
        if (review.neighborhood() == null) {
            return;
        }
        renderNeighborList(out, "callers", review.neighborhood().callers());
        renderNeighborList(out, "callees", review.neighborhood().callees());
    }

    private static void renderNeighborList(StringBuilder out, String label, NeighborList list) {
        out.append("    ").append(label).append(":\n");
        for (Neighbor n : list.neighbors()) {
            out.append("        ").append(n.artifactId()).append(" [").append(n.confidence()).append("] ")
                    .append(evidenceLabel(n.evidence())).append('\n');
        }
        if (list.truncated()) {
            out.append("        (").append(list.omittedCount()).append(" omitted; ")
                    .append(list.followupHandle()).append(")\n");
        }
    }

    private static void renderImpact(StringBuilder out, TargetReview review) {
        if (review.impact() == null) {
            return;
        }
        out.append("    reverseImpact:\n");
        for (ImpactRef r : review.impact().reverseImpact()) {
            out.append("        ").append(r.artifactId()).append(" (hops=").append(r.hops()).append(") ")
                    .append(evidenceLabel(r.evidence())).append('\n');
        }
        if (review.impact().truncated()) {
            out.append("        (").append(review.impact().omittedCount()).append(" omitted; ")
                    .append(review.impact().followupHandle()).append(")\n");
        }
    }

    private static void renderCoverage(StringBuilder out, TargetReview review) {
        if (review.coverage() == null) {
            return;
        }
        // Feature 334: the split is printed from the coverage view's counts, so it stays truthful even when
        // the list below is trimmed to nothing; each entry states HOW it covers, so a name match can never
        // read as verification.
        out.append("    coverage [").append(review.coverage().direction())
                .append(", callEvidenceCount=").append(review.coverage().callEvidenceCount())
                .append(", namingOnlyCount=").append(review.coverage().namingOnlyCount())
                .append(review.coverage().coverageGap() ? ", GAP" : "").append("]:\n");
        for (CoverageRef r : review.coverage().coveringTests()) {
            out.append("        ").append(r.artifactId()).append(" [").append(r.evidenceKind())
                    .append(", ").append(r.confidence()).append("] ")
                    .append(evidenceLabel(r.evidence())).append('\n');
        }
    }

    private static void renderSmells(StringBuilder out, TargetReview review) {
        if (review.smells() == null) {
            return;
        }
        out.append("    smells: ").append(review.smells().detectorAvailable()
                ? review.smells().findings().size() + " findings" : "(detector unavailable)").append('\n');
    }

    private static void renderClaimChecks(StringBuilder out, ReviewPacket packet) {
        var checks = packet.deterministic().claimChecks();
        if (checks.isEmpty()) {
            return;
        }
        out.append("  claimChecks:\n");
        for (var c : checks) {
            out.append("    [").append(c.verdict()).append("] ").append(c.type())
                    .append(" ").append(c.subject());
            if (!c.value().isBlank()) {
                out.append(" (").append(c.value()).append(')');
            }
            if (!c.reason().isBlank()) {
                out.append(" — ").append(c.reason());
            }
            out.append('\n');
        }
    }

    private static void renderArchitecture(StringBuilder out, TargetReview review) {
        if (review.architecture() == null) {
            return;
        }
        var a = review.architecture();
        out.append("    architecture: module=").append(a.module().isBlank() ? "(unknown)" : a.module());
        if (a.instability() != null) {
            out.append(" instability=").append(String.format(java.util.Locale.ROOT, "%.3f", a.instability().value()))
                    .append(" (Ce=").append(a.instability().ce()).append(", Ca=").append(a.instability().ca())
                    .append(')');
        } else {
            out.append(" instability=n/a");
        }
        out.append(" cyclic=").append(a.cyclic());
        if (a.cyclic()) {
            out.append(" path=").append(String.join("->", a.cyclePath()));
        }
        out.append(" hub=").append(a.hub().isHub()).append(" (aff=").append(a.hub().afferent())
                .append(", eff=").append(a.hub().efferent()).append(')');
        if (!a.role().isBlank()) {
            out.append(" role=").append(a.role());
        }
        out.append('\n');
    }

    private static void renderDiagnostics(StringBuilder out, ReviewPacket packet) {
        if (packet.meta().diagnostics().isEmpty()) {
            return;
        }
        out.append("  diagnostics:\n");
        for (ReviewDiagnostic d : packet.meta().diagnostics()) {
            out.append("      [").append(d.severity()).append("] ").append(d.code())
                    .append(": ").append(d.message()).append('\n');
        }
    }

    private static String evidenceLabel(java.util.List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return "(no evidence)";
        }
        Evidence e = evidence.get(0);
        StringBuilder b = new StringBuilder(e.sourcePath() == null ? "" : e.sourcePath());
        if (e.lineStart() != null) {
            b.append(':').append(e.lineStart());
        }
        // Feature 338 (FR-013): MCP JSON and CLI text must agree on the distinction. A `:1` that is
        // a real declaration line and a `:1` that is a whole-file placeholder read identically here
        // otherwise, which is the defect this feature removes.
        if (e.precision() != null) {
            b.append(" (").append(e.precision().name()).append(')');
        }
        return b.toString();
    }
}
