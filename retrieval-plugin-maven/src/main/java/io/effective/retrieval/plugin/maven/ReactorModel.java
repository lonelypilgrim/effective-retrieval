package io.effective.retrieval.plugin.maven;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

/**
 * Feature 155 — the pure result of {@link MavenReactorReader}: the parsed reactor poms (each with resolved
 * own-GA, packaging, parentGa, raw {@code /project/dependencies/dependency} deps, declared submodules, the
 * slash-normalized modulePath, and version honesty) plus the reader's diagnostics. The artifact + link
 * extractors consume this; the reader mints no {@code Artifact}/{@code Link} itself (plugin-first: parsing is
 * separate from minting).
 */
public record ReactorModel(List<MavenReactorReader.ParsedPom> poms, List<Diagnostic> diagnostics) {
    public ReactorModel {
        poms = List.copyOf(poms == null ? List.of() : poms);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
