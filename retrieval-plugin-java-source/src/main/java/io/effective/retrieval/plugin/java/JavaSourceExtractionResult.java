package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

public record JavaSourceExtractionResult(
        List<Artifact> artifacts,
        List<Diagnostic> diagnostics
) {
    public JavaSourceExtractionResult {
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
