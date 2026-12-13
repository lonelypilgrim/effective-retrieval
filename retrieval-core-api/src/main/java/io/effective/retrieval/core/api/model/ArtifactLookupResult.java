package io.effective.retrieval.core.api.model;

import java.util.List;

public record ArtifactLookupResult(
        ResolutionQuery query,
        List<String> candidates,
        ResolutionState state,
        List<Diagnostic> diagnostics
) {
    public ArtifactLookupResult {
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        int size = candidates.size();
        if (state == ResolutionState.UNIQUE && size != 1) {
            throw new IllegalArgumentException("UNIQUE resolution requires one candidate");
        }
        if (state == ResolutionState.AMBIGUOUS && size < 2) {
            throw new IllegalArgumentException("AMBIGUOUS resolution requires multiple candidates");
        }
        if (state == ResolutionState.UNRESOLVED && size != 0) {
            throw new IllegalArgumentException("UNRESOLVED resolution must not have candidates");
        }
    }
}
