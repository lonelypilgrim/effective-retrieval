package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 154 — the Spring Data JPA plugin. A re-parse-light {@link SpringDataRepositoryExtractor} mints ONE
 * artifact kind ({@code springdata.repository}); a {@link SpringDataLinkExtractor} derives the two link types
 * ({@code repository_for_entity}, {@code queries_entity}) from the artifact snapshot; a
 * {@link SpringDataRoleClassifier} anchors {@code role.repository}. NO {@code springdata.query_method} kind
 * (gate-1 Position 3 roadmap deviation). Core MUST NOT depend on this plugin.
 */
public class SpringDataJpaRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "spring-data-jpa";

    /** INFO sample limit for the two budgeted honesty diagnostics (struts/web-xml convention). */
    private static final int UNRESOLVED_SAMPLE_LIMIT = 10;

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.0",
            List.of(), List.of(),
            List.of("springdata.repository"),
            List.of(SpringDataLinkExtractor.REPOSITORY_FOR_ENTITY, SpringDataLinkExtractor.QUERIES_ENTITY),
            SpringDataDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("spring-data-jpa.repository-extractor"),
            List.of(new PluginConfigKey("filePatterns", "list<string>",
                    List.of("*.java"),
                    "File NAME glob patterns for the Java source the repository extractor parses (default: "
                            + "*.java). The java source roots are governed by the standard project source-root "
                            + "resolution; this is a documented default, not a hard-coded layout.")));

    private final SpringDataRepositoryExtractor artifactExtractor = new SpringDataRepositoryExtractor();
    private final SpringDataLinkExtractor linkExtractor = new SpringDataLinkExtractor();
    private final SpringDataRoleClassifier roleClassifier = new SpringDataRoleClassifier();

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
            context.budgetDiagnostics(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED, UNRESOLVED_SAMPLE_LIMIT);
            context.budgetDiagnostics(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED,
                    UNRESOLVED_SAMPLE_LIMIT);
            return linkExtractor.extract(context.artifacts(), context::emitBudgeted);
        });
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!"springdata.repository".equals(artifact.kind())) {
            return artifact.summary();
        }
        Object entityType = artifact.fields().get("entityType");
        StringBuilder summary = new StringBuilder("Spring Data repository ").append(artifact.name());
        if (entityType instanceof String entity && !entity.isBlank()) {
            summary.append(" → ").append(entity);
        }
        return summary.toString();
    }
}
