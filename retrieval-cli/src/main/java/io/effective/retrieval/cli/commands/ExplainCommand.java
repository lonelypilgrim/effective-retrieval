package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Set;

public record ExplainCommand(
        String artifactId,
        int maxHops,
        double minScore,
        int maxResults,
        int maxResponseSize,
        String cursor,
        Set<String> allowedLinkTypes,
        Set<String> allowedArtifactKinds
) {
    public ExplainCommand(String artifactId, int maxHops, double minScore, int maxResults, int maxResponseSize) {
        this(artifactId, maxHops, minScore, maxResults, maxResponseSize, null, Set.of(), Set.of());
    }

    public ExplainCommand {
        allowedLinkTypes = Set.copyOf(allowedLinkTypes == null ? Set.of() : allowedLinkTypes);
        allowedArtifactKinds = Set.copyOf(allowedArtifactKinds == null ? Set.of() : allowedArtifactKinds);
    }

    public FlowExplanationQuery toQuery() {
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxHops,
                defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), allowedLinkTypes, Set.of());
        return new FlowExplanationQuery(artifactId, controls, allowedArtifactKinds, cursor);
    }

    public String render(FlowExplanationResult result) {
        StringBuilder output = new StringBuilder();
        output.append(result.summary()).append('\n');
        output.append("Confidence: highest=").append(result.responseConfidence().highest())
                .append(", lowest=").append(result.responseConfidence().lowest())
                .append(", counts=").append(result.responseConfidence().countsByBand()).append('\n');
        for (FlowStep step : result.steps()) {
            output.append("  [").append(step.order()).append("] ")
                    .append(step.artifactId()).append(" (")
                    .append(step.linkType()).append(", confidence=")
                    .append(step.confidence()).append(")").append('\n');
        }
        if (!result.dataStoresReached().isEmpty()) {
            output.append("Data stores reached (").append(result.dataStoresReached().size()).append("):\n");
            result.dataStoresReached().forEach(ds -> {
                output.append("  - ").append(ds.artifactId());
                if (ds.name() != null && !ds.name().isBlank()) {
                    output.append(" — ").append(ds.name());
                }
                output.append(" (").append(ds.kind());
                if (ds.accessMode() != null) {
                    output.append(", access=").append(ds.accessMode());
                }
                output.append(")\n");
            });
        }
        return output.toString();
    }
}
