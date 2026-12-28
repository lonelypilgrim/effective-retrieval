package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

public class SpringBeansRetrievalPlugin implements RetrievalPlugin, io.effective.retrieval.core.api.plugin.ServiceSyntax.Wiring,
        io.effective.retrieval.core.api.plugin.ServiceSyntax.Mapping {
    @Override public boolean supports(String name) {
        return SpringEndpointArtifactExtractor.supports(name);
    }
    @Override public java.util.Optional<java.util.function.BiPredicate<String,String>> injection() {
        return java.util.Optional.of((marker,literal)->
                "org.springframework.beans.factory.annotation.Autowired".equals(marker)
                && "org.springframework.beans.factory.annotation.Qualifier".equals(literal));
    }
    @Override public java.util.Optional<String> marker(String name) {
        return switch(name) {
            case "org.springframework.context.annotation.Primary","org.springframework.context.annotation.Profile",
                 "org.springframework.beans.factory.annotation.Qualifier",
                 "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty" ->
                    java.util.Optional.of(name.substring(name.lastIndexOf('.')+1));
            default -> java.util.Optional.empty();
        };
    }

    /**
     * Feature 150 — INFO sample limit for {@code spring.endpoint_unresolved} (controllers whose source is
     * not indexed). Matches the struts/javascript budget convention (10).
     */
    private static final int ENDPOINT_UNRESOLVED_SAMPLE_LIMIT = 10;

    /**
     * Feature 377 / ROADMAP #262 — this plugin's OWN documentation, declared on its descriptor.
     *
     * <p>Feature 372 parked these bodies in {@code retrieval-mcp}'s
     * {@code mcp/plugin-docs/sections.json} with a named removal condition: "delete this file when
     * plugins declare their own {@link PluginDocumentation} in their descriptor". This is that
     * deletion. Bodies are byte-identical to the resource; nothing was authored, reworded or added.
     *
     * <p>{@code sourcePath} is deliberately EMPTY. The content is authored here, so there is no file
     * to cite, and an invented path would be exactly the fabricated metadata feature 372 removed from
     * {@code get_plugin_info}. Neither {@code title} nor {@code sourcePath} is served today.
     */
    private static final List<PluginDocumentation> DOCUMENTATION = List.of(
            new PluginDocumentation("spring-beans", List.of(
                    new PluginDocumentationSection("overview", "Overview", "",
                            "Spring beans retrieval model: spring.bean artifacts, configured_as Java definition links, injects bean dependency links, and diagnostics-first no-link handling including spring.configured_as_unresolved."))));

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "spring-beans",
            "0.1.3",
            List.of(new PluginDependency("PLUGIN", "java-source", "[0.1.0,1.0.0)", false, "")),
            List.of(),
            List.of("spring.bean", SpringEndpointArtifactExtractor.KIND),
            List.of("configured_as", "injects", SpringEndpointLinkExtractor.LINK_TYPE,
                    SpringHttpInvokesLinkExtractor.LINK_TYPE,
                    // Feature 522: native Feign @RequestLine client -> the route endpoint it calls.
                    FeignRequestLineLinkExtractor.LINK_TYPE),
            List.of(
                    SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_NAME,
                    SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_ALIAS,
                    SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED,
                    SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                    SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED,
                    SpringExtractionDiagnosticCodes.QUALIFIER_UNRESOLVED,
                    SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED,
                    SpringExtractionDiagnosticCodes.META_ANNOTATION_UNSUPPORTED,
                    SpringExtractionDiagnosticCodes.BEAN_METHOD_UNSUPPORTED,
                    SpringExtractionDiagnosticCodes.PARSE_FAILURE,
                    SpringExtractionDiagnosticCodes.READ_FAILURE,
                    SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                    SpringExtractionDiagnosticCodes.EVIDENCE_REDUCED_PRECISION,
                    SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                    SpringExtractionDiagnosticCodes.XML_UNRESOLVED_REF,
                    // Feature 517 (D7): a mapping path that does not fold to a constant.
                    SpringExtractionDiagnosticCodes.MAPPING_PATH_UNRESOLVED,
                    SpringEndpointLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                    SpringEndpointLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                    // Feature 344 (FR-016): one recovered client path exact-matching MORE THAN ONE endpoint.
                    SpringHttpInvokesLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                    // Feature 522 (FR-003, FR-005): a request line matching several endpoints; a non-literal one.
                    FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                    FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL
            ),
            List.of(),
            List.of(),
            DOCUMENTATION
    );

    private final SpringBeanArtifactExtractor annotationExtractor = new SpringBeanArtifactExtractor();
    private final SpringXmlBeanArtifactExtractor xmlExtractor = new SpringXmlBeanArtifactExtractor();
    private final SpringInjectionLinkExtractor linkExtractor = new SpringInjectionLinkExtractor();
    private final SpringXmlInjectionLinkExtractor xmlLinkExtractor = new SpringXmlInjectionLinkExtractor();
    private final SpringArchitecturalRoleClassifier roleClassifier = new SpringArchitecturalRoleClassifier();
    private final SpringTypeRoleClassifier typeRoleClassifier = new SpringTypeRoleClassifier();
    private final SpringEndpointArtifactExtractor endpointExtractor = new SpringEndpointArtifactExtractor();
    private final SpringEndpointLinkExtractor endpointLinkExtractor = new SpringEndpointLinkExtractor();
    private final SpringEndpointRoleClassifier endpointRoleClassifier = new SpringEndpointRoleClassifier();
    // Feature 344 (ROADMAP #167): the client-side HTTP rendezvous extractor. Implements LinkExtractor
    // directly (it needs the LinkContext for ParseService + the file selector), so it is registered as an
    // instance — NOT via the SpringEndpointLinkExtractor lambda adapter, which exists only because that
    // extractor takes a Consumer<Diagnostic> and never sees a context.
    private final SpringHttpInvokesLinkExtractor httpInvokesLinkExtractor = new SpringHttpInvokesLinkExtractor();
    // Feature 522: the native Feign request-line extractor, a separate class and a separate contract (verb-checked,
    // normalised paths, kind-agnostic like 367), registered after 344's.
    private final FeignRequestLineLinkExtractor feignRequestLineLinkExtractor = new FeignRequestLineLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(
                (projectRoot, context) -> {
                    SpringAnnotationExtractionResult result = annotationExtractor.extractWithDiagnostics(projectRoot,
                            context.projectProfile(),
                            io.effective.retrieval.javaparse.ParseService.forRun(context));
                    result.diagnostics().forEach(context::emit);
                    return result.artifacts();
                },
                (projectRoot, context) -> {
                    SpringXmlExtractionResult result = xmlExtractor.extractWithDiagnostics(projectRoot,
                            context.projectProfile());
                    result.diagnostics().forEach(context::emit);
                    return result.artifacts();
                },
                // Feature 517 (D7): the context overload folds mapping paths through the run's shared
                // constant table and emits spring.mapping_path_unresolved to the context.
                (projectRoot, context) -> endpointExtractor.extract(projectRoot, context)
        );
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor, xmlLinkExtractor, httpInvokesLinkExtractor, feignRequestLineLinkExtractor,
                context -> {
            context.budgetDiagnostics(SpringEndpointLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                    ENDPOINT_UNRESOLVED_SAMPLE_LIMIT);
            return endpointLinkExtractor.extract(context.artifacts(), context::emitBudgeted);
        });
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier, typeRoleClassifier, endpointRoleClassifier);
    }

    /**
     * Feature 249 (FR-005): the spring-beans plugin owns the {@code spring.endpoint} entrypoint kind. Its
     * handler resolves via the single-hop {@code spring.endpoint.handled_by} link this plugin's
     * {@link SpringEndpointLinkExtractor} mints.
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(new EntrypointKindDeclaration(SpringEndpointArtifactExtractor.KIND,
                List.of(SpringEndpointLinkExtractor.LINK_TYPE)));
    }

    @Override
    public String summarize(Artifact artifact) {
        if (SpringEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
            Object verbs = artifact.fields().get("httpMethods");
            Object urls = artifact.fields().get("urlPatterns");
            String verbText = verbs instanceof List<?> l && !l.isEmpty()
                    ? String.join("|", l.stream().map(String::valueOf).toList()) : "ALL";
            String urlText = urls instanceof List<?> l && !l.isEmpty()
                    ? String.join(",", l.stream().map(String::valueOf).toList()) : artifact.name();
            return "Spring endpoint " + verbText + " " + urlText
                    + " → " + artifact.fields().get("handlerType") + "#" + artifact.fields().get("handlerMethod");
        }
        return artifact.summary();
    }
}
