package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.util.List;

public record PluginStatus(
        String pluginId,
        String version,
        PluginRunStatus runStatus,
        int artifactCount,
        int linkCount,
        List<Diagnostic> diagnostics,
        List<DiagnosticSummary> diagnosticSummaries
) {
    public PluginStatus(
            String pluginId,
            String version,
            PluginRunStatus runStatus,
            int artifactCount,
            int linkCount,
            List<Diagnostic> diagnostics
    ) {
        this(pluginId, version, runStatus, artifactCount, linkCount, diagnostics, List.of());
    }

    public PluginStatus {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("pluginId is required");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("version is required");
        }
        if (artifactCount < 0) {
            throw new IllegalArgumentException("artifactCount must be >= 0");
        }
        if (linkCount < 0) {
            throw new IllegalArgumentException("linkCount must be >= 0");
        }
        runStatus = java.util.Objects.requireNonNull(runStatus, "runStatus");
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        diagnosticSummaries = List.copyOf(diagnosticSummaries == null ? List.of() : diagnosticSummaries);
    }
}
