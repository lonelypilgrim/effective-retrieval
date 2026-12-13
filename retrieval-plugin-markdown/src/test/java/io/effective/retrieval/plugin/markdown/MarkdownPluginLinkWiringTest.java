package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The plugin's single link extractor wires contains + references + supersession over the snapshot and
 * registers the budget for the high-cardinality reference codes. This pins the production wiring path
 * (LinkContext → all three linkers), not just the linkers in isolation.
 */
class MarkdownPluginLinkWiringTest {

    private LinkContext linkContext(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), null);
        return new LinkContext(profile, q -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    @Test
    void linkExtractorEmitsContainsReferencesAndSupersession() {
        // Build a full snapshot: a guide file+section referencing a real class, plus a superseded pair.
        List<Artifact> snapshot = new ArrayList<>();
        snapshot.addAll(MarkdownTestSupport.extract("docs/guides/refs.md",
                "# Persistence\n\nUse `org.example.Foo`.\n").artifacts());
        snapshot.add(JavaFixtures.javaClass("org.example.Foo"));
        snapshot.addAll(MarkdownTestSupport.extractAll(MarkdownConfig.defaults(List.of(), false, false),
                new java.util.LinkedHashMap<>(Map.of(
                        "docs/adr/0035.md", "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nx\n",
                        "docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# New\n\ny\n")))
                .artifacts());

        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        LinkContext ctx = linkContext(snapshot);
        List<Link> links = plugin.linkExtractors().get(0).extract(ctx);

        assertThat(links).anyMatch(l -> l.type().equals("doc.contains"));
        assertThat(links).anyMatch(l -> l.type().equals("doc.references")
                && l.targetId().equals("java.class:org.example.Foo"));
        assertThat(links).anyMatch(l -> l.type().equals("doc.superseded_by"));
        assertThat(links).anyMatch(l -> l.type().equals("doc.supersedes"));
    }

    @Test
    void linkExtractorRegistersTheReferenceDiagnosticBudget() {
        // 15 unresolved spans → budget-sampled to <= 10 via the plugin's registered budget.
        List<String> spans = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            spans.add("org.example.missing_" + i);
        }
        List<Artifact> snapshot = List.of(JavaFixtures.docSection("doc.section:docs/x.md#h", spans));
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        LinkContext ctx = linkContext(snapshot);
        plugin.linkExtractors().get(0).extract(ctx);
        long emitted = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.reference_unresolved")).count();
        assertThat(emitted).isLessThanOrEqualTo(MarkdownDiagnosticCodes.SAMPLE_LIMIT).isGreaterThan(0);
    }

    @Test
    void linkExtractorOnAnEmptySnapshotEmitsNoLinks() {
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        LinkContext ctx = linkContext(List.of());
        assertThat(plugin.linkExtractors().get(0).extract(ctx)).isEmpty();
    }

    @Test
    void thePluginExposesExactlyOneArtifactExtractorAndOneLinkExtractor() {
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
    }

    @Test
    void summarizeReturnsTheArtifactSummaryForDocKinds() {
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        Artifact section = MarkdownTestSupport.extract("README.md", "# H\n\n## Setup\n\nbody\n")
                .byId("doc.section:README.md#setup");
        assertThat(plugin.summarize(section)).isEqualTo(section.summary()).isNotBlank();
    }

    @Test
    void linkExtractorEmitsSupersessionUnresolvedForADanglingTarget() {
        List<Artifact> snapshot = new ArrayList<>(MarkdownTestSupport.extract("docs/adr/0035.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/missing.md\n---\n# Old\n\nbody\n").artifacts());
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        LinkContext ctx = linkContext(snapshot);
        List<Link> links = plugin.linkExtractors().get(0).extract(ctx);
        assertThat(links).noneMatch(l -> l.type().equals("doc.superseded_by"));
        assertThat(ctx.diagnostics()).extracting(d -> d.code())
                .contains("markdown.supersession_unresolved");
    }
}
