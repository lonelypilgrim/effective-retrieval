package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Feature 350 (ROADMAP #187) — the JAX-RS plugin. Mints one {@code jaxrs.endpoint} per designator
 * method on a {@code @Path}-annotated root class <em>or interface</em>, one {@code jaxrs.application}
 * per {@code @ApplicationPath} type, and bridges each endpoint to its handler {@code java.method}.
 *
 * <p><b>{@code PER_FILE_SAFE} is earned, not asserted.</b> Both artifact extractors derive each
 * artifact solely from the file being processed. The only cross-file fact in the feature — which
 * application an endpoint mounts under — is a LINK, and link extraction is recomputed project-wide
 * from the artifact set on every run, so it cannot go stale. This is the shipped {@code db.table}
 * shape read correctly: {@code MyBatisRetrievalPlugin} keeps the token because its cross-file
 * aggregate is a separate ARTIFACT, never a field on the per-file one. Putting the deployment prefix
 * on the endpoint would have forfeited the token and forced a full rebuild on every incremental
 * re-index of every project — including projects with no JAX-RS at all.
 *
 * <p><b>{@code edgeTypeDeclarations} is deliberately EMPTY.</b> {@code PluginDescriptor}'s accessor
 * derives bare-name declarations from {@code linkTypes()} only when the explicit list is empty; a
 * partially-populated explicit list silently deletes every other type from the registry. Not opting
 * in avoids the hazard entirely rather than navigating it.
 *
 * <p><b>The bridge is a namespaced {@code jaxrs.endpoint.handled_by}, never the shared
 * {@code calls}.</b> Reusing {@code calls} would pollute every kind-unfiltered reverse-{@code calls}
 * consumer ({@code impact}, {@code recommend_tests}, reverse {@code traverse}, the global count) with
 * a synthetic entrypoint→method caller across a node-kind boundary those consumers do not expect —
 * the defect feature 249 recorded as its post-impl H1.
 */
public class JaxrsRetrievalPlugin implements RetrievalPlugin {
    @Override public java.util.Optional<io.effective.retrieval.core.api.plugin.EmbeddingProjection> embedding() {
        return java.util.Optional.of(new io.effective.retrieval.core.api.plugin.EmbeddingProjection() {
            public String kind() {return JaxrsEndpointArtifactExtractor.KIND;}
            public String revision() {return "endpoint-v1";}
            private String join(Object values) {
                if (!(values instanceof List<?> list) || list.isEmpty()
                        || list.stream().anyMatch(x->!(x instanceof String s) || s.isBlank())) throw new IllegalArgumentException();
                return String.join(" ",list.stream().map(String.class::cast).toList());
            }
            public String prepare(io.effective.retrieval.core.api.model.Artifact a,String body,String generation) {
                var fields=a.fields();
                if (!(fields.get("handlerType") instanceof String owner) || !(fields.get("handlerMethod") instanceof String method)
                        || !generation.equals(a.generationId()) || !"".equals(fields.get("inheritedFrom"))
                        || !a.qualifiedName().startsWith(owner+"#"+method+"(")) throw new IllegalArgumentException();
                return join(fields.get("httpMethods"))+" "+join(fields.get("urlPatterns"))+" "+owner+"."+method;
            }
        });
    }

    static final String PLUGIN_ID = "jaxrs";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.1",
            List.of(), List.of(),
            List.of(JaxrsEndpointArtifactExtractor.KIND, JaxrsApplicationArtifactExtractor.KIND),
            List.of(JaxrsHandlerLinkExtractor.LINK_TYPE, JaxrsMountedUnderLinkExtractor.LINK_TYPE),
            JaxrsDiagnostics.ALL,
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(IncrementalCapabilities.PER_FILE_SAFE),
            List.of());

    private final JaxrsEndpointArtifactExtractor endpointExtractor =
            new JaxrsEndpointArtifactExtractor();
    private final JaxrsApplicationArtifactExtractor applicationExtractor =
            new JaxrsApplicationArtifactExtractor();
    private final JaxrsHandlerLinkExtractor handlerLinkExtractor = new JaxrsHandlerLinkExtractor();
    private final JaxrsMountedUnderLinkExtractor mountedUnderLinkExtractor =
            new JaxrsMountedUnderLinkExtractor();
    private final JaxrsRoleClassifier roleClassifier = new JaxrsRoleClassifier();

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
        return List.of(
                (projectRoot, context) -> endpointExtractor.extract(projectRoot, context),
                (projectRoot, context) -> applicationExtractor.extract(projectRoot, context));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(
                context -> handlerLinkExtractor.extract(context.artifacts()),
                context -> {
                    // FR-011a: a tie at the longest package prefix refuses the link AND says so.
                    // The sink exists because the diagnostic has to be emitted from the context,
                    // while the tie is only detectable inside the association — returning links and
                    // swallowing the ambiguity would make an unmounted endpoint indistinguishable
                    // from one whose mount was refused.
                    List<JaxrsMountedUnderLinkExtractor.AmbiguousMount> ambiguous = new ArrayList<>();
                    List<io.effective.retrieval.core.api.model.Link> links =
                            mountedUnderLinkExtractor.extract(context.artifacts(), ambiguous);
                    context.budgetDiagnostics(JaxrsDiagnostics.APPLICATION_PATH_AMBIGUOUS,
                            JaxrsDiagnostics.SAMPLE_LIMIT);
                    for (var mount : ambiguous) {
                        // The source location and generation id are carried, not left blank: a
                        // generation-filtered diagnostics channel drops an entry with no generation,
                        // and a refusal nobody can locate is barely better than no refusal at all.
                        context.emitBudgeted(JaxrsDiagnostics.of(
                                JaxrsDiagnostics.APPLICATION_PATH_AMBIGUOUS,
                                "Endpoint " + mount.endpointId() + " matches "
                                        + mount.applicationTypes().size() + " @ApplicationPath types "
                                        + "at the same longest package prefix ("
                                        + String.join(", ", mount.applicationTypes())
                                        + "); no mount link is published.",
                                mount.endpointSourceLocation(), mount.generationId(),
                                java.util.Map.of("endpointId", mount.endpointId(),
                                        "applicationTypes", mount.applicationTypes())));
                    }
                    // Without this the tie refusals are capped at 20 samples and carry NO summary,
                    // so their true count is unrecoverable — the same defect the corpus run found on
                    // the artifact extractors.
                    context.flushDiagnosticBudgets();
                    return links;
                });
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    /**
     * FR-018 — registers {@code jaxrs.endpoint} with the single-hop handler chain, so the
     * registry-driven {@code trace_boundary_flow} resolves the handler to the underlying
     * {@code java.method} (where the {@code calls} edges live) and runs the forward walk from THERE.
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(new EntrypointKindDeclaration(JaxrsEndpointArtifactExtractor.KIND,
                List.of(JaxrsHandlerLinkExtractor.LINK_TYPE)));
    }

    @Override
    public String summarize(Artifact artifact) {
        if (JaxrsEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
            Object verbs = artifact.fields().get("httpMethods");
            Object urls = artifact.fields().get("urlPatterns");
            String verbText = verbs instanceof List<?> l && !l.isEmpty()
                    ? String.join("|", l.stream().map(String::valueOf).toList()) : "ALL";
            String urlText = urls instanceof List<?> l && !l.isEmpty()
                    ? String.join(",", l.stream().map(String::valueOf).toList())
                    // FR-014: an endpoint whose template was withheld names its handler instead of
                    // pretending to a URL. The gap is visible in the summary, not papered over.
                    : "(template unresolved)";
            return "JAX-RS endpoint " + verbText + " " + urlText + " → "
                    + artifact.fields().get("handlerType") + "#" + artifact.fields().get("handlerMethod");
        }
        if (JaxrsApplicationArtifactExtractor.KIND.equals(artifact.kind())) {
            return "JAX-RS application " + artifact.fields().get("applicationPath")
                    + " (" + artifact.fields().get("applicationType") + ")";
        }
        return artifact.summary();
    }
}
