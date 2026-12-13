package io.effective.retrieval.core.api.workflow;

import java.util.List;
import java.util.Map;

public record PluginPlaybook(
        String id,
        String workflowIntentId,
        String title,
        String documentationRef,
        List<String> requiredCapabilities,
        Map<String, Object> evidenceSemantics,
        List<String> diagnostics,
        Map<String, Object> bounds
) {
    public PluginPlaybook {
        id = id == null ? "" : id.trim();
        workflowIntentId = workflowIntentId == null ? "" : workflowIntentId.trim();
        title = title == null ? "" : title.trim();
        documentationRef = documentationRef == null ? "" : documentationRef.trim();
        requiredCapabilities = List.copyOf(requiredCapabilities == null ? List.of() : requiredCapabilities);
        evidenceSemantics = Map.copyOf(evidenceSemantics == null ? Map.of() : evidenceSemantics);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        bounds = Map.copyOf(bounds == null ? Map.of() : bounds);
    }
}

