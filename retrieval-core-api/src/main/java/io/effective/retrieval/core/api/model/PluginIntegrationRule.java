package io.effective.retrieval.core.api.model;

public record PluginIntegrationRule(
        String id,
        String sourceKind,
        String targetKind,
        String linkType,
        LinkExtractionScope linkExtractionScope,
        String invalidationRule
) {
}
