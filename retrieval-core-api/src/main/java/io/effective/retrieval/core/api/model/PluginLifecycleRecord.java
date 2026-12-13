package io.effective.retrieval.core.api.model;

import java.util.List;

public record PluginLifecycleRecord(
        String pluginId,
        String version,
        String compatibleCoreRange,
        List<String> artifactKinds,
        List<String> linkTypes,
        List<String> tools,
        List<String> docs,
        String classloaderIsolationMode,
        PluginLifecycleState state,
        List<String> diagnostics
) {
    public PluginLifecycleRecord {
        pluginId = required(pluginId, "pluginId");
        version = required(version, "version");
        compatibleCoreRange = required(compatibleCoreRange, "compatibleCoreRange");
        artifactKinds = List.copyOf(artifactKinds == null ? List.of() : artifactKinds);
        linkTypes = List.copyOf(linkTypes == null ? List.of() : linkTypes);
        tools = List.copyOf(tools == null ? List.of() : tools);
        docs = List.copyOf(docs == null ? List.of() : docs);
        classloaderIsolationMode = required(classloaderIsolationMode, "classloaderIsolationMode");
        state = java.util.Objects.requireNonNull(state, "state");
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if (state == PluginLifecycleState.FAILED && diagnostics.isEmpty()) {
            throw new IllegalArgumentException("failed plugin lifecycle records require diagnostics");
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
