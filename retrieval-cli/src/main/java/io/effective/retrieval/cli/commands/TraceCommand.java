package io.effective.retrieval.cli.commands;

public record TraceCommand(
        String fromArtifactId,
        String toArtifactId,
        String allowedLinkTypes,
        String intermediateKinds,
        int maxHops,
        double minScore,
        int maxResults,
        int maxResponseSize
) {
}
