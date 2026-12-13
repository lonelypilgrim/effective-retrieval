package io.effective.retrieval.core.api.workflow;

import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Set;

public record WorkflowBounds(
        int maxResults,
        int maxResponseSize,
        int maxDepth,
        int maxHops,
        double minScore
) {
    public WorkflowBounds {
        if (maxResults <= 0 || maxResponseSize <= 0 || maxDepth <= 0 || maxHops <= 0) {
            throw new IllegalArgumentException("bounds must be positive");
        }
        if (minScore < 0.0 || minScore > 1.0) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
    }

    public static WorkflowBounds defaults() {
        return new WorkflowBounds(10, 32768, 6, 6, 0.25);
    }

    public RetrievalControls toRetrievalControls() {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth, 200, true,
                Set.of(), Set.of());
    }
}

