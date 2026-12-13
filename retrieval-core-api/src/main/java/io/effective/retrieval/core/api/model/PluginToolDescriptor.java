package io.effective.retrieval.core.api.model;

import java.util.List;

public record PluginToolDescriptor(
        String name,
        String description,
        String inputSchemaRef,
        String outputSchemaRef,
        int maxResponseSize,
        String timeoutClass,
        List<String> requiredCapabilities,
        List<String> documentationRefs,
        String cliEquivalentStatus,
        String mcpOnlyReason
) {
    public PluginToolDescriptor {
        requiredCapabilities = List.copyOf(requiredCapabilities == null ? List.of() : requiredCapabilities);
        documentationRefs = List.copyOf(documentationRefs == null ? List.of() : documentationRefs);
    }
}
