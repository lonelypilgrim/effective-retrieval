package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

public record HibernateMappingExtractionResult(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
    public HibernateMappingExtractionResult {
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
