package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

public record SpringAnnotationExtractionResult(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
    public SpringAnnotationExtractionResult {
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
