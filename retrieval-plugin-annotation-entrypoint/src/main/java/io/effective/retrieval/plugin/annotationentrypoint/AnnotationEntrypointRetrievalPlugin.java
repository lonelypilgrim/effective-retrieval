package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;
import java.util.Set;

/**
 * Feature 249 (B2, D9) — the framework-agnostic annotation-entrypoint plugin. It reads its trigger
 * annotation list from {@code pluginSettings.annotation-entrypoint.annotations} (NO framework name in
 * code), mints one {@code entrypoint.annotated} artifact per matched method ({@code role.entry}, INFERRED
 * annotation-site evidence, optional mapped {@code urlPatterns}/{@code httpMethods}), and registers
 * {@code entrypoint.annotated} via {@link #entrypointKinds()} with the single-hop handler chain
 * {@code [entrypoint.annotated.handled_by]} so forward {@code trace_boundary_flow} resolves the handler to
 * the underlying {@code java.method} and walks {@code calls} from THERE.
 *
 * <p>Post-impl H1: this plugin OWNS a dedicated namespaced link type
 * {@code entrypoint.annotated.handled_by} for the entrypoint→method bridge (mirrors spring/web's
 * {@code *.handled_by}) instead of reusing the shared {@code calls} edge. Reusing {@code calls} polluted
 * every kind-unfiltered reverse-{@code calls} consumer ({@code impact}, {@code recommend_tests}, reverse
 * {@code traverse}, the global {@code calls} count) with a synthetic entrypoint→method caller across a
 * node-kind boundary those consumers do not expect. Core depends on this plugin not at all.
 */
public class AnnotationEntrypointRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "annotation-entrypoint";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.1",
            List.of(), List.of(),
            List.of(AnnotationEntrypointArtifactExtractor.KIND),
            // Post-impl H1: this plugin OWNS the namespaced bridge link type
            // 'entrypoint.annotated.handled_by' (entrypoint.annotated → java.method) so the entrypoint
            // handler-resolution chain does NOT overload the shared 'calls' edge and pollute reverse-calls
            // consumers. 'calls' stays single-owner (java-source).
            List.of(AnnotationEntrypointMethodLinkExtractor.LINK_TYPE),
            // Feature 517 (D8): a mapped attribute that does not fold to a constant.
            List.of(AnnotationEntrypointConfig.MALFORMED_CODE, AnnotationEntrypointArtifactExtractor.ATTRIBUTE_UNRESOLVED),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(
                    new PluginConfigKey("annotations", "list<string>", List.of(),
                            "Trigger annotation names (simple names or FQNs) whose annotated methods (or the "
                                    + "public methods of annotated types) are minted as entrypoint.annotated "
                                    + "entrypoints. No default — unconfigured mints nothing."),
                    new PluginConfigKey("attributeMapping", "map<string,string>", null,
                            "Optional flat map of annotation attribute name → canonical field "
                                    + "(e.g. path: urlPatterns, method: httpMethods).")));

    private final AnnotationEntrypointArtifactExtractor extractor =
            new AnnotationEntrypointArtifactExtractor();
    private final AnnotationEntrypointRoleClassifier roleClassifier =
            new AnnotationEntrypointRoleClassifier();
    private final AnnotationEntrypointMethodLinkExtractor methodLinkExtractor =
            new AnnotationEntrypointMethodLinkExtractor();

    @Override
    public Set<String> receiptInputSuffixes() {
        return Set.of(".java");
    }

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        // Feature 517 (D8): the context overload folds mapped attributes through the run's constant table.
        return List.of((projectRoot, context) -> extractor.extract(projectRoot, context));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> methodLinkExtractor.extract(context.artifacts()));
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    /**
     * Feature 249 (FR-012, D9; post-impl H1): register {@code entrypoint.annotated} with the single-hop
     * handler chain {@code [entrypoint.annotated.handled_by]} so the registry-driven
     * {@code trace_boundary_flow} resolves the handler to the underlying {@code java.method} (where the
     * {@code calls} edges live) and runs the forward {@code calls}* walk from THERE. (Was a SELF/empty
     * chain when the bridge reused {@code calls}; the dedicated link type now makes the chain explicit and
     * keeps the SELF core capability for genuinely self-handling kinds.)
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(new EntrypointKindDeclaration(AnnotationEntrypointArtifactExtractor.KIND,
                List.of(AnnotationEntrypointMethodLinkExtractor.LINK_TYPE)));
    }

    @Override
    public String summarize(Artifact artifact) {
        if (AnnotationEntrypointArtifactExtractor.KIND.equals(artifact.kind())) {
            Object verbs = artifact.fields().get("httpMethods");
            Object urls = artifact.fields().get("urlPatterns");
            String verbText = verbs instanceof List<?> l && !l.isEmpty()
                    ? String.join("|", l.stream().map(String::valueOf).toList()) : "ALL";
            String urlText = urls instanceof List<?> l && !l.isEmpty()
                    ? String.join(",", l.stream().map(String::valueOf).toList()) : artifact.name();
            return "Annotation entrypoint " + verbText + " " + urlText
                    + " → " + artifact.fields().get("handlerType") + "#" + artifact.fields().get("handlerMethod");
        }
        return artifact.summary();
    }
}
