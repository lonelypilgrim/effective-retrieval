package io.effective.retrieval.plugin.maven;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.List;

/**
 * Feature 155 — the Maven module-graph plugin (the 15th in the roster). A {@link MavenReactorReader} (the O-1
 * single hardened-parse path) feeds a {@link MavenModuleArtifactExtractor} (one {@code build.maven.module} per
 * reactor module) and a {@link MavenReactorLinkExtractor} ({@code declares_dependency}/{@code parent_of}/
 * {@code aggregates}). Core MUST NOT depend on this plugin and MUST NOT mint {@code build.*} artifacts.
 */
public class MavenRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "maven";

    /** INFO sample limit for the budgeted honesty diagnostic (struts/web-xml/spring-data convention). */
    private static final int UNRESOLVED_SAMPLE_LIMIT = 10;

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.0",
            List.of(), List.of(),
            List.of(MavenModuleArtifactExtractor.KIND),
            List.of(MavenReactorLinkExtractor.DECLARES_DEPENDENCY, MavenReactorLinkExtractor.PARENT_OF,
                    MavenReactorLinkExtractor.AGGREGATES),
            MavenDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("maven.reactor-module-graph"),
            List.of(new PluginConfigKey("filePatterns", "list<string>",
                    List.of("pom.xml"),
                    "File NAME glob patterns for Maven reactor poms (default: pom.xml). Reactor discovery is "
                            + "auto-detecting via the recursive <modules> walk from the project root; this is a "
                            + "documented default, not a hard-coded layout.")));

    private final MavenModuleArtifactExtractor artifactExtractor = new MavenModuleArtifactExtractor();
    private final MavenReactorReader reader = new MavenReactorReader();
    private final MavenReactorLinkExtractor linkExtractor = new MavenReactorLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(artifactExtractor);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            context.budgetDiagnostics(MavenDiagnosticCodes.DEPENDENCY_EXTERNAL, UNRESOLVED_SAMPLE_LIMIT);
            context.budgetDiagnostics(MavenDiagnosticCodes.PARENT_UNRESOLVED, UNRESOLVED_SAMPLE_LIMIT);
            Path projectRoot = context.projectProfile() == null ? null : context.projectProfile().projectRoot();
            if (projectRoot == null) {
                return List.of();
            }
            ReactorModel model = reader.read(projectRoot);
            MavenReactorLinkExtractor.Result result = linkExtractor.extract(model);
            result.diagnostics().forEach(context::emitBudgeted);
            return result.links();
        });
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!MavenModuleArtifactExtractor.KIND.equals(artifact.kind())) {
            return artifact.summary();
        }
        Object groupId = artifact.fields().get(MavenModuleFields.GROUP_ID);
        Object artifactId = artifact.fields().get(MavenModuleFields.ARTIFACT_ID);
        Object packaging = artifact.fields().get(MavenModuleFields.PACKAGING);
        return "Maven module " + groupId + ":" + artifactId + " (" + packaging + ")";
    }
}
