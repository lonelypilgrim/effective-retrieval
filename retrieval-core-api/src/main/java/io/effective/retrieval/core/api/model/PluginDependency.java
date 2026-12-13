package io.effective.retrieval.core.api.model;

public record PluginDependency(
        String type,
        String id,
        String versionRange,
        boolean optional,
        String degradeBehavior
) {
}
