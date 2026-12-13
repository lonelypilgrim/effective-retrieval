package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

public record PluginSummary(String id, String version, String status, List<Diagnostic> validationDiagnostics) {
    public PluginSummary {
        validationDiagnostics = List.copyOf(validationDiagnostics == null ? List.of() : validationDiagnostics);
    }
}
