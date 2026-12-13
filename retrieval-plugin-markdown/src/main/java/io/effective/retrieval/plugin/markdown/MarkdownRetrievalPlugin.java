package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 161 — the Markdown/docs plugin. Parses Markdown (flexmark CommonMark) into {@code doc.file}/
 * {@code doc.section} artifacts with the cross-cutting {@code docKind}/{@code docStatus}/{@code docTrust}
 * trust model (3-layer {@link DocClassifier}), the EXACT {@code doc.contains} + supersession links, and
 * INFERRED validated {@code doc.references} links. Core MUST NOT depend on this plugin (Plugin-First);
 * the enums + {@link DocTrust#derive} live here (not in core). v1 has NO query-time trust behavior.
 */
public class MarkdownRetrievalPlugin implements RetrievalPlugin {

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            MarkdownConfig.PLUGIN_ID, "0.1.0",
            List.of(), List.of(),
            List.of(MarkdownNames.KIND_FILE, MarkdownNames.KIND_SECTION),
            List.of(MarkdownNames.LINK_CONTAINS, MarkdownNames.LINK_REFERENCES,
                    MarkdownNames.LINK_SUPERSEDED_BY, MarkdownNames.LINK_SUPERSEDES),
            MarkdownDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("markdown.docs",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; file + section artifacts derive from each .md's own
                    // content (the cross-doc references/supersedes joins are LINK extractors).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            MarkdownConfig.CONFIG_KEYS);

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(this::extract);
    }

    private List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        MarkdownConfig config = MarkdownConfig.read(context);
        MarkdownFileExtractor extractor = new MarkdownFileExtractor(config);
        return extractor.extract(projectRoot, context::emit, context.pathAwareAcceptor(projectRoot));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            context.budgetDiagnostics(MarkdownDiagnosticCodes.REFERENCE_UNRESOLVED,
                    MarkdownDiagnosticCodes.SAMPLE_LIMIT);
            context.budgetDiagnostics(MarkdownDiagnosticCodes.REFERENCE_AMBIGUOUS,
                    MarkdownDiagnosticCodes.SAMPLE_LIMIT);
            MarkdownConfig config = MarkdownConfig.read(context);
            List<Artifact> artifacts = context.artifacts();
            List<Link> links = new ArrayList<>();
            links.addAll(ContainsLinker.extract(artifacts));
            links.addAll(new MarkdownReferenceResolver(config.referenceCap)
                    .extract(artifacts, context::emitBudgeted));
            links.addAll(SupersessionLinker.extract(artifacts, context::emit));
            return links;
        });
    }

    @Override
    public String summarize(Artifact artifact) {
        return switch (artifact.kind()) {
            case MarkdownNames.KIND_FILE, MarkdownNames.KIND_SECTION -> artifact.summary();
            default -> artifact.summary();
        };
    }
}
