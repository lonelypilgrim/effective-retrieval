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
import java.util.Optional;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;

/**
 * Feature 154 — the Spring Data JPA plugin. A re-parse-light {@link SpringDataRepositoryExtractor} mints ONE
 * artifact kind ({@code springdata.repository}); a {@link SpringDataLinkExtractor} derives the two link types
 * ({@code repository_for_entity}, {@code queries_entity}) from the artifact snapshot; a
 * {@link SpringDataRoleClassifier} anchors {@code role.repository}. NO {@code springdata.query_method} kind
 * (gate-1 Position 3 roadmap deviation). Core MUST NOT depend on this plugin.
 */
public class SpringDataJpaRetrievalPlugin implements RetrievalPlugin, ServiceSyntax.Repository {
    // Source evidence only. A repository domain says nothing about its active store.
    @Override public Optional<ServiceSyntax.Domain> domain(String qualified,String source) {
        if (source.contains("\\u")) return Optional.empty();
        var parse=new com.github.javaparser.JavaParser().parse(source);
        if (!parse.isSuccessful()) return Optional.empty();
        var unit=parse.getResult().orElseThrow();
        var imports=new java.util.HashMap<String,String>();
        for (var i:unit.getImports()) {
            if (i.isAsterisk() || i.isStatic() ||
                    imports.put(i.getName().getIdentifier(),i.getNameAsString())!=null) return Optional.empty();
        }
        String parent="org.springframework.data.keyvalue.repository.KeyValueRepository";
        if (!parent.equals(imports.get("KeyValueRepository"))
                || !"org.springframework.stereotype.Repository".equals(imports.get("Repository"))
                || unit.getPackageDeclaration().isEmpty() || unit.getTypes().size()!=1
                || unit.findAll(TypeDeclaration.class).size()!=1
                || !(unit.getType(0) instanceof ClassOrInterfaceDeclaration repo) || !repo.isInterface()
                || imports.containsKey(repo.getNameAsString()) || !repo.getTypeParameters().isEmpty()
                || !repo.getFullyQualifiedName().filter(qualified::equals).isPresent()
                || repo.getAnnotations().stream().filter(a->a.getNameAsString().equals("Repository")).count()!=1)
            return Optional.empty();
        var parents=repo.getExtendedTypes().stream().filter(t->t.getTypeArguments().isPresent()
                || t.getNameAsString().equals("KeyValueRepository")).toList();
        if (parents.size()!=1 || !parents.getFirst().getNameWithScope().equals("KeyValueRepository")) return Optional.empty();
        var args=parents.getFirst().getTypeArguments().orElse(null);
        if (args==null || args.size()!=2 || args.stream().anyMatch(t->!t.isClassOrInterfaceType()
                || t.asClassOrInterfaceType().getScope().isPresent() || t.asClassOrInterfaceType().getTypeArguments().isPresent()))
            return Optional.empty();
        String entity=imports.get(args.get(0).asClassOrInterfaceType().getNameAsString());
        return Optional.ofNullable(entity).map(id->new ServiceSyntax.Domain(id,parent,repo.getName().getBegin().orElseThrow().line));
    }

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
