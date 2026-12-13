package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;

public record SpringXmlExtractionResult(
        List<Artifact> artifacts,
        List<Diagnostic> diagnostics,
        List<Link> injectionLinks) {
    public SpringXmlExtractionResult {
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        injectionLinks = List.copyOf(injectionLinks == null ? List.of() : injectionLinks);
    }
}
