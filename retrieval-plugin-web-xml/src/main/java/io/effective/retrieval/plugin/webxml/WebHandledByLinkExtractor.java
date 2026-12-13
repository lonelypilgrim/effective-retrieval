package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 150 — emits EXACT {@code web.handled_by} links {@code web.servlet|web.filter|web.listener →
 * java.class:<FQN>} when the declared class FQN is present in the index, joined via a java-artifact-by-FQN
 * index built from {@code context.artifacts()} (FR-007).
 *
 * <p>When the class is NOT in the index (external framework type) → a {@code web-xml.handled_by_unresolved}
 * INFO diagnostic + NO link (NEVER a false EXACT link, NEVER a HEURISTIC link). A {@code <jsp-file>} servlet
 * (no {@code servletClass} field) → no link attempt and NO diagnostic (absence of a class is expected).
 */
final class WebHandledByLinkExtractor {

    static final String LINK_TYPE = "web.handled_by";
    static final String PRODUCER = WebXmlDiagnosticCodes.PRODUCER;
    static final String GENERATION_ID = "graph-1";

    private static final List<String> JAVA_TYPE_KINDS =
            List.of("java.class", "java.interface", "java.enum", "java.record");

    List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        Map<String, Artifact> javaTypesByFqn = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            if (JAVA_TYPE_KINDS.contains(a.kind())) {
                // First wins on collision (deterministic; java-source ids are already unique by FQN).
                javaTypesByFqn.putIfAbsent(a.qualifiedName(), a);
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact a : artifacts) {
            String fqn = classFqn(a);
            if (fqn == null) {
                // No declared class (e.g. jsp-file servlet, class-less listener): no attempt, no diagnostic.
                continue;
            }
            Artifact target = javaTypesByFqn.get(fqn);
            if (target == null) {
                sink.accept(unresolved(a, fqn));
                continue;
            }
            links.add(link(a, target, fqn));
        }
        return links;
    }

    /** Returns the declared class FQN for a servlet/filter/listener artifact, else null. */
    private static String classFqn(Artifact a) {
        return switch (a.kind()) {
            case WebXmlArtifactExtractor.KIND_SERVLET -> stringField(a, "servletClass");
            case WebXmlArtifactExtractor.KIND_FILTER -> stringField(a, "filterClass");
            case WebXmlArtifactExtractor.KIND_LISTENER -> stringField(a, "listenerClass");
            default -> null;
        };
    }

    private Link link(Artifact source, Artifact target, String fqn) {
        int line = firstLine(source);
        Evidence evidence = new Evidence(PRODUCER, source.sourceLocation(), line, line, "",
                "web.xml " + source.kind() + " handled by class " + fqn, Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
        String id = source.id() + ":" + LINK_TYPE + ":" + target.id();
        return new Link(id, source.id(), target.id(), LINK_TYPE, Confidence.EXACT,
                source.kind() + " " + source.name() + " handled by " + fqn,
                Map.of(), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic unresolved(Artifact source, String fqn) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("className", fqn);
        return new Diagnostic(WebXmlDiagnosticCodes.HANDLED_BY_UNRESOLVED, DiagnosticSeverity.INFO,
                source.kind() + " " + source.id() + " names class " + fqn
                        + " which is not an indexed source type (external framework class).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "This is expected for framework/library classes outside the project source; no link emitted.",
                GENERATION_ID, PRODUCER, details);
    }

    private static String stringField(Artifact a, String field) {
        Object v = a.fields().get(field);
        return v instanceof String s && !s.isBlank() ? s : null;
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
