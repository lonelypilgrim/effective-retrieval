package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 249 (D5/FR-007/FR-016; post-impl H1) — bridges each {@code entrypoint.annotated} node to its
 * underlying {@code java.method} via the plugin-OWNED, namespaced {@code entrypoint.annotated.handled_by}
 * link (mirrors spring/web's {@code *.handled_by}). This resolves the entrypoint's handler to the
 * {@code java.method} where the {@code calls} edges actually live, so {@code trace_boundary_flow} walks the
 * forward {@code calls}* chain from THERE.
 *
 * <p>The original design reused the shared {@code calls} edge for this bridge, but because all plugin link
 * outputs merge into one snapshot, a {@code calls} edge {@code entrypoint.annotated → java.method} polluted
 * every kind-unfiltered reverse-{@code calls} consumer ({@code impact}, {@code recommend_tests} reverse
 * radius, reverse {@code traverse}, the global {@code calls} count). A dedicated namespaced link type keeps
 * {@code calls} single-meaning and single-owner (java-source) and confines this edge to the entrypoint
 * handler-resolution chain, which the registry-driven trace walks explicitly.
 *
 * <p>The {@code entrypoint.annotated:<FQCN>#<sig>} id shares its {@code <FQCN>#<sig>} suffix with
 * {@code java.method:<FQCN>#<sig>}, so the target is derived by prefix swap and minted ONLY when that
 * {@code java.method} is actually indexed (no dangling link). INFERRED confidence + annotation-site
 * evidence (Principle III).
 */
public class AnnotationEntrypointMethodLinkExtractor {

    static final String LINK_TYPE = "entrypoint.annotated.handled_by";
    static final String PRODUCER = "annotation-entrypoint";
    private static final String GENERATION_ID = "graph-1";
    private static final String JAVA_METHOD_PREFIX = "java.method:";
    private static final String ENTRYPOINT_PREFIX = AnnotationEntrypointArtifactExtractor.KIND + ":";

    public List<Link> extract(List<Artifact> artifacts) {
        Set<String> javaMethodIds = new HashSet<>();
        for (Artifact artifact : artifacts) {
            if ("java.method".equals(artifact.kind())) {
                javaMethodIds.add(artifact.id());
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (!AnnotationEntrypointArtifactExtractor.KIND.equals(artifact.kind())) {
                continue;
            }
            String suffix = artifact.id().substring(ENTRYPOINT_PREFIX.length());
            String methodId = JAVA_METHOD_PREFIX + suffix;
            if (javaMethodIds.contains(methodId)) {
                links.add(link(artifact, methodId));
            }
        }
        return links;
    }

    private Link link(Artifact entrypoint, String methodId) {
        int line = firstLine(entrypoint);
        String reason = "annotation entrypoint method body (" + methodId + ")";
        Evidence evidence = new Evidence(PRODUCER, entrypoint.sourceLocation(), line, line, "", reason,
                Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE);
        String id = entrypoint.id() + ":" + LINK_TYPE + ":" + methodId;
        return new Link(id, entrypoint.id(), methodId, LINK_TYPE, Confidence.INFERRED, reason, Map.of(),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private static int firstLine(Artifact artifact) {
        if (!artifact.evidence().isEmpty() && artifact.evidence().get(0).lineStart() != null) {
            return artifact.evidence().get(0).lineStart();
        }
        return 1;
    }
}
