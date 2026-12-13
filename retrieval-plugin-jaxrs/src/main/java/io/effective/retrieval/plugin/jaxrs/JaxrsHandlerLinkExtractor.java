package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 350 (FR-017, FR-017a) — bridges {@code jaxrs.endpoint} to its handler {@code java.method}.
 *
 * <p><b>The link type is namespaced and owned by this plugin; it is NOT the shared {@code calls}.</b>
 * Reusing {@code calls} would inject a synthetic entrypoint→method caller across a node-kind boundary
 * into every kind-unfiltered reverse-{@code calls} consumer — {@code impact},
 * {@code recommend_tests}, reverse {@code traverse}, the global {@code calls} count. Feature 249
 * recorded that as its post-impl H1 after shipping it the other way.
 *
 * <p><b>No link is minted when no matching {@code java.method} exists.</b> A dangling bridge is worse
 * than a missing one: it makes {@code trace_boundary_flow} report a handler chain that terminates in
 * nothing, which reads as a broken graph rather than as an absent Java plugin. With the Java plugin
 * absent (FR-024) every endpoint is still minted and simply has no bridge, and the boundary tool
 * reports its typed unresolved-handler outcome — the honest answer.
 */
public class JaxrsHandlerLinkExtractor {

    static final String LINK_TYPE = "jaxrs.endpoint.handled_by";
    static final String PRODUCER = "jaxrs";
    private static final String JAVA_METHOD_KIND = "java.method";

    public List<Link> extract(List<Artifact> artifacts) {
        Set<String> javaMethodIds = new HashSet<>();
        List<Artifact> endpoints = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (JAVA_METHOD_KIND.equals(artifact.kind())) {
                javaMethodIds.add(artifact.id());
            } else if (JaxrsEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
                endpoints.add(artifact);
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact endpoint : endpoints) {
            String targetId = JAVA_METHOD_KIND + ":" + endpoint.qualifiedName();
            if (!javaMethodIds.contains(targetId)) {
                continue;
            }
            links.add(link(endpoint, targetId));
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private static Link link(Artifact endpoint, String targetId) {
        // FR-017a: EXACT for a class-declared root; INFERRED for an interface-declared one, because
        // the binding that makes an interface a resource is the same runtime binding that makes the
        // implementing method its handler. The link asserts the same fact as the artifact, so it
        // carries the same evidence — path and 1-based range of the designator method.
        boolean interfaceDeclared = "interface".equals(endpoint.fields().get("rootDeclaration"));
        Confidence confidence = interfaceDeclared ? Confidence.INFERRED : Confidence.EXACT;
        Evidence artifactEvidence = endpoint.evidence().isEmpty() ? null : endpoint.evidence().getFirst();
        Evidence evidence = artifactEvidence == null
                ? new Evidence(PRODUCER, endpoint.sourceLocation(), null, null, "",
                        "JAX-RS endpoint handler bridge", confidence, EvidencePrecision.FILE_LEVEL)
                : new Evidence(PRODUCER, artifactEvidence.sourcePath(), artifactEvidence.lineStart(),
                        artifactEvidence.lineEnd(), "", "JAX-RS endpoint handler bridge", confidence,
                        artifactEvidence.precision());
        return new Link(LINK_TYPE + ":" + endpoint.id() + "->" + targetId,
                endpoint.id(), targetId, LINK_TYPE, confidence,
                "JAX-RS resource method handles this endpoint",
                Map.of(), PRODUCER, endpoint.generationId(), List.of(evidence));
    }
}
