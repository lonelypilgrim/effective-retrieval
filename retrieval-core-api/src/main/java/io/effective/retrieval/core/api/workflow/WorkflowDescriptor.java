package io.effective.retrieval.core.api.workflow;

import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.List;

public record WorkflowDescriptor(
        String id,
        String version,
        String intentId,
        String pluginId,
        String title,
        int priority,
        List<String> requiredCapabilities,
        List<String> optionalCapabilities,
        List<WorkflowStep> steps,
        WorkflowBounds bounds,
        List<String> evidenceExpectations,
        List<String> diagnosticCodes,
        List<String> playbookRefs,
        String degradeBehavior
) {
    public WorkflowDescriptor {
        id = NamespacedName.requireValid(id, "workflow descriptor id");
        version = version == null || version.isBlank() ? "1" : version.trim();
        intentId = NamespacedName.requireValid(intentId, "workflow intent id");
        pluginId = pluginId == null || pluginId.isBlank() ? inferredPluginId(id) : pluginId.trim();
        title = required(title, "title");
        requiredCapabilities = List.copyOf(requiredCapabilities == null ? List.of() : requiredCapabilities);
        optionalCapabilities = List.copyOf(optionalCapabilities == null ? List.of() : optionalCapabilities);
        steps = List.copyOf(steps == null ? List.of() : steps);
        bounds = bounds == null ? WorkflowBounds.defaults() : bounds;
        evidenceExpectations = List.copyOf(evidenceExpectations == null ? List.of() : evidenceExpectations);
        diagnosticCodes = List.copyOf(diagnosticCodes == null ? List.of() : diagnosticCodes);
        playbookRefs = List.copyOf(playbookRefs == null ? List.of() : playbookRefs);
        degradeBehavior = degradeBehavior == null ? "" : degradeBehavior.trim();
    }

    public WorkflowDescriptor withId(String id) {
        return new WorkflowDescriptor(id, version, intentId, pluginId, title, priority, requiredCapabilities,
                optionalCapabilities, steps, bounds, evidenceExpectations, diagnosticCodes, playbookRefs,
                degradeBehavior);
    }

    public WorkflowDescriptor withPriority(int priority) {
        return new WorkflowDescriptor(id, version, intentId, pluginId, title, priority, requiredCapabilities,
                optionalCapabilities, steps, bounds, evidenceExpectations, diagnosticCodes, playbookRefs,
                degradeBehavior);
    }

    public WorkflowDescriptor withRequiredCapabilities(List<String> requiredCapabilities) {
        return new WorkflowDescriptor(id, version, intentId, pluginId, title, priority, requiredCapabilities,
                optionalCapabilities, steps, bounds, evidenceExpectations, diagnosticCodes, playbookRefs,
                degradeBehavior);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static String inferredPluginId(String id) {
        int index = id.lastIndexOf('.');
        if (index < 0 || index == id.length() - 1) {
            throw new IllegalArgumentException("pluginId is required");
        }
        return id.substring(index + 1);
    }
}
