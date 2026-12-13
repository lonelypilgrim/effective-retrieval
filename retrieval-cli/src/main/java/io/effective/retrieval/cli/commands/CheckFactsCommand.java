package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.WitnessHop;

/**
 * Feature 321: the CLI {@code check-facts} command. Parses its options into the SAME
 * {@code FactClaim} list the MCP tool builds and renders the batch as text; {@code --format json}
 * reuses {@code CheckFactsTool.toPayload} for byte-parity with MCP (constitution rule 5).
 *
 * <p>Rendering rules that are contract, not cosmetics: every verdict prints its evidence line or its
 * structural marker (never blank), an {@code open} posture prints the licenses-nothing sentence
 * rather than leaving the reader to infer it from a token, the rollup prints all six counters
 * including zeros, and the caveat prints once per run.
 */
public record CheckFactsCommand(boolean failOnRefuted) {

    public String render(ClaimBatchResult batch) {
        StringBuilder out = new StringBuilder();
        for (ClaimResult r : batch.results()) {
            out.append(String.format("%-18s %-16s %s%n", r.verdict().token(),
                    r.claim().predicate().token(), subjectLine(r)));
            if (r.posture() != null) {
                out.append("  posture=").append(r.posture().token()).append("  ")
                        .append(r.reason()).append(System.lineSeparator());
            } else {
                out.append("  ").append(r.reason()).append(System.lineSeparator());
            }
            for (ClaimEvidence e : r.evidence()) {
                out.append("    ").append(evidenceLine(e)).append(System.lineSeparator());
            }
            if (r.subject().candidatesTotal() > 1) {
                out.append("    ambiguous: ").append(r.subject().candidatesTotal())
                        .append(" candidates; matched ").append(r.subject().resolvedId())
                        .append(System.lineSeparator());
            }
            appendWitnessPath(out, r);
            for (ClaimCandidate c : r.candidates()) {
                out.append("    nearest: ").append(c.qualifiedName() != null ? c.qualifiedName() : c.id())
                        .append(" (").append(c.kind() != null ? c.kind() + ", " : "")
                        .append("distance ").append(c.distance()).append(')').append(System.lineSeparator());
            }
        }
        out.append("rollup:");
        for (ClaimVerdict v : ClaimVerdict.values()) {
            out.append(' ').append(v.token()).append('=').append(batch.rollup().getOrDefault(v, 0));
        }
        out.append("  (omitted ").append(batch.omittedCount()).append(')')
                .append(System.lineSeparator());
        out.append("freshness: ").append(batch.freshness())
                .append("   generationId: ").append(batch.generationId())
                .append(System.lineSeparator());
        for (String d : batch.diagnostics()) {
            out.append("diagnostic: ").append(d).append(System.lineSeparator());
        }
        out.append(batch.caveat()).append(System.lineSeparator());
        return out.toString();
    }

    /** Feature 496: the hop chain on one line, then each hop's evidence; a self-reach says so instead. */
    private static void appendWitnessPath(StringBuilder out, ClaimResult r) {
        if (r.witnessPath() == null) {
            return;
        }
        if (r.witnessPath().isEmpty()) {
            out.append("    path: (self-reach, depth 0)").append(System.lineSeparator());
            return;
        }
        out.append("    path: ").append(r.witnessPath().getFirst().from());
        for (WitnessHop hop : r.witnessPath()) {
            out.append(" -").append(hop.type()).append("-> ").append(hop.to());
        }
        out.append(System.lineSeparator());
        for (WitnessHop hop : r.witnessPath()) {
            out.append("      ").append(evidenceLine(hop.evidence())).append(System.lineSeparator());
        }
    }

    private static String evidenceLine(ClaimEvidence e) {
        return e.structural() ? "(no source line) " + e.detail() : e.sourcePath() + ":" + e.lineStart() + "-" + e.lineEnd();
    }

    private static String subjectLine(ClaimResult r) {
        String s = r.subject().ref();
        if (r.claim().edgeType() != null) {
            s += " -" + r.claim().edgeType() + "->";
        }
        if (r.object() != null) {
            s += " " + r.object().ref();
        }
        if (r.claim().kind() != null) {
            s += " : " + r.claim().kind();
        }
        return s;
    }

    /**
     * Exit code for a completed batch. A batch CONTAINING refutations still exits 0 by default —
     * the verdicts are the output, not the process result — and {@code --fail-on-refuted} is the
     * opt-in for CI. A verification phase that failed the build by default would be adopted by
     * nobody, which is this feature's own top risk.
     */
    public int exitCode(ClaimBatchResult batch) {
        return failOnRefuted && batch.hasRefutation() ? 1 : 0;
    }
}
