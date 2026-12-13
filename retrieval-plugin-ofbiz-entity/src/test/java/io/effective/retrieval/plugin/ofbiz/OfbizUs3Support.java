package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;

/**
 * Feature 256 — shared US3 driver: index a temp corpus through BOTH phases (artifact extractor then
 * link extractor) exactly as the runtime does, returning the artifacts, links, and the link-phase
 * context so tests can assert exact edges + exact diagnostics.
 */
final class OfbizUs3Support {

    final List<Artifact> artifacts;
    final List<Link> links;
    final ExtractionContext artifactContext;
    final LinkContext linkContext;

    private OfbizUs3Support(List<Artifact> artifacts, List<Link> links,
            ExtractionContext artifactContext, LinkContext linkContext) {
        this.artifacts = artifacts;
        this.links = links;
        this.artifactContext = artifactContext;
        this.linkContext = linkContext;
    }

    static OfbizUs3Support index(OfbizFixture fixture, Path projectRoot) {
        ExtractionContext artifactContext = fixture.extractionContext();
        List<Artifact> artifacts = new OfbizEntityModelExtractor().extract(projectRoot, artifactContext);
        LinkContext linkContext = fixture.linkContext(artifacts);
        List<Link> links = new OfbizDelegatorLinkExtractor().extract(linkContext);
        return new OfbizUs3Support(artifacts, links, artifactContext, linkContext);
    }

    List<Link> linksOfType(String type) {
        return links.stream().filter(l -> type.equals(l.type())).toList();
    }

    List<DiagnosticSummary> summary(String code) {
        return linkContext.diagnosticSummaries().stream()
                .filter(s -> code.equals(s.code())).toList();
    }

    long diagnosticCount(String code) {
        return linkContext.diagnostics().stream().filter(d -> code.equals(d.code())).count();
    }

    List<Artifact> tables() {
        return artifacts.stream().filter(a -> "db.table".equals(a.kind())).toList();
    }
}
