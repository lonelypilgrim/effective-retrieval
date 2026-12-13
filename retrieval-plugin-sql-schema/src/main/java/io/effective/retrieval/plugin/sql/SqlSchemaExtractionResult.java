package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

public record SqlSchemaExtractionResult(
        List<Artifact> artifacts,
        List<Diagnostic> diagnostics,
        int ownerPatternCapHits
) {
    public SqlSchemaExtractionResult {
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if (ownerPatternCapHits < 0) {
            throw new IllegalArgumentException("ownerPatternCapHits must be >= 0");
        }
    }
}
