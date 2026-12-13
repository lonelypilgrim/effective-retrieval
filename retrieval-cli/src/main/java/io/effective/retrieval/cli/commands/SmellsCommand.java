package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Feature 236: the CLI {@code smells} command. Parses its options into the SHARED
 * {@link DetectSmellsRequest} (the same request the MCP {@code detect_smells} tool builds — constitution
 * rule 5) and renders the bounded {@link DetectSmellsResult} as text. JSON output reuses
 * {@code DetectSmellsTool.toPayload} for byte-parity with MCP.
 */
public record SmellsCommand(
        String scope,
        String smellKindsCsv,
        Integer maxFindings,
        String minConfidence,
        String cursor
) {
    public DetectSmellsRequest toRequest() {
        return new DetectSmellsRequest(scope, splitKinds(smellKindsCsv), maxFindings, confidence(minConfidence),
                cursor);
    }

    public String render(DetectSmellsResult result) {
        StringBuilder out = new StringBuilder();
        out.append("status=").append(result.status())
                .append(" freshness=").append(result.freshness())
                .append(" findings=").append(result.findingsCount());
        if (result.omittedCount() > 0) {
            out.append(" omitted=").append(result.omittedCount());
        }
        if (result.nextCursor() != null) {
            out.append(" nextCursor=").append(result.nextCursor());
        }
        out.append('\n');
        for (SmellFinding f : result.findings()) {
            out.append("- [").append(f.severityBand()).append("] ").append(f.smellKind())
                    .append(" ").append(f.smellId())
                    .append(" (confidence=").append(f.confidence()).append(")").append('\n');
            out.append("    subjects: ").append(String.join(", ", f.subjects())).append('\n');
            if (!f.metrics().isEmpty()) {
                out.append("    metrics: ").append(f.metrics()).append('\n');
            }
            for (SmellEvidence ev : f.evidence()) {
                if (ev.structural()) {
                    out.append("    evidence (structural, no source line): ").append(ev.detail()).append('\n');
                } else {
                    out.append("    evidence: ").append(ev.path())
                            .append(":").append(ev.lineStart()).append("-").append(ev.lineEnd()).append('\n');
                }
            }
            if (!f.followUp().isEmpty()) {
                out.append("    followUp: ").append(String.join(", ", f.followUp())).append('\n');
            }
        }
        return out.toString();
    }

    private static Set<String> splitKinds(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(part -> !part.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Confidence confidence(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Confidence.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
