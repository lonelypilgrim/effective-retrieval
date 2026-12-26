package io.effective.retrieval.plugin.spring;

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
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Link signed endpoints to their unique same-file Java declaration. Older name-only
 * inputs keep the historical overload warning and deterministic selection. When no
 * methods exist the indexed controller class remains an inferred fallback.
 */
public class SpringEndpointLinkExtractor {

    static final String PRODUCER = "spring-beans";
    static final String LINK_TYPE = "spring.endpoint.handled_by";
    static final String DIAGNOSTIC_AMBIGUOUS = "spring.endpoint_ambiguous";
    static final String DIAGNOSTIC_UNRESOLVED = "spring.endpoint_unresolved";
    private static final String GENERATION_ID = "graph-1";
    /**
     * The line emitted when the endpoint artifact located none. Kept at the pre-338 value so no served
     * span moves; the FILE_LEVEL member on that branch is what discloses that it is a placeholder.
     */
    private static final int PLACEHOLDER_LINE = 1;

    public List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        SpringBeanIndex index = SpringBeanIndex.from(artifacts);
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (!SpringEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
                continue;
            }
            String handlerType = stringField(artifact, "handlerType");
            String handlerMethod = stringField(artifact, "handlerMethod");
            if (handlerType == null || handlerMethod == null) {
                sink.accept(unresolved(artifact, handlerType, handlerMethod));
                continue;
            }
            List<Artifact> methods = index.methodsFor(handlerType, handlerMethod);
            String signature = artifact.qualifiedName();
            String unsigned = handlerType + "#" + handlerMethod;
            if (!methods.isEmpty() && !(unsigned.equals(signature) && artifact.id().equals("spring.endpoint:" + unsigned))) {
                List<Artifact> matches = methods.stream()
                        .filter(method -> method.qualifiedName().equals(signature)).toList();
                if (matches.size() != 1 || !artifact.id().equals("spring.endpoint:" + signature)
                        || !matches.getFirst().id().equals("java.method:" + signature)
                        || artifact.sourceLocation() == null || artifact.sourceLocation().isBlank()
                        || !artifact.sourceLocation().equals(matches.getFirst().sourceLocation())) {
                    sink.accept(unresolved(artifact, handlerType, handlerMethod));
                    continue;
                }
                methods = matches;
            }
            if (methods.size() == 1) {
                links.add(link(artifact, methods.get(0), Confidence.EXACT,
                        "Spring endpoint handled by method " + methods.get(0).qualifiedName()));
                continue;
            }
            if (methods.size() >= 2) {
                Artifact picked = methods.get(0); // already sorted by id (lexicographically smallest).
                List<String> rejected = methods.stream().skip(1).map(Artifact::id).toList();
                sink.accept(ambiguous(artifact, picked.id(), rejected));
                links.add(link(artifact, picked, Confidence.EXACT,
                        "Spring endpoint handled by method " + picked.qualifiedName() + " (overload pick)"));
                continue;
            }
            // Zero method candidates → INFERRED java.class fallback when the type is indexed.
            Optional<Artifact> type = index.typeByQualifiedName(handlerType);
            if (type.isPresent()) {
                links.add(link(artifact, type.get(), Confidence.INFERRED,
                        "Spring endpoint handler class (method signature not resolved)"));
                continue;
            }
            sink.accept(unresolved(artifact, handlerType, handlerMethod));
        }
        return links;
    }

    private Link link(Artifact endpoint, Artifact target, Confidence confidence, String reason) {
        // Feature 338: two constructions, selected by whether the ENDPOINT artifact actually located a
        // line. When it did, that line is the endpoint's FIRST evidence line (its handler-method
        // declaration start) — a real position, but not a bound on the link fact, so PARTIAL_LINE.
        // When it did not, the 1 below is the pre-338 placeholder for a position nobody ever found; it
        // is emitted unchanged (no served span moves), and PARTIAL_LINE would still claim the file was
        // localised to a line, which it was not.
        Integer line = locatedFirstLine(endpoint);
        Evidence evidence;
        if (line != null) {
            evidence = new Evidence(PRODUCER, endpoint.sourceLocation(), line, line, "", reason, confidence,
                    EvidencePrecision.PARTIAL_LINE);
        } else {
            evidence = new Evidence(PRODUCER, endpoint.sourceLocation(), PLACEHOLDER_LINE, PLACEHOLDER_LINE,
                    "", reason, confidence, EvidencePrecision.FILE_LEVEL);
        }
        String id = endpoint.id() + ":" + LINK_TYPE + ":" + target.id();
        return new Link(id, endpoint.id(), target.id(), LINK_TYPE, confidence, reason, Map.of(),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic ambiguous(Artifact endpoint, String pickedId, List<String> rejected) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("endpointId", endpoint.id());
        details.put("pickedMethodId", pickedId);
        details.put("rejectedMethodIds", rejected);
        String message = "Multiple handler-method overloads match this endpoint; picked the "
                + "lexicographically-smallest signature.";
        return new Diagnostic(DIAGNOSTIC_AMBIGUOUS, DiagnosticSeverity.WARN, message,
                List.of(endpoint.id()), endpoint.sourceLocation(), List.of(),
                "Disambiguate by removing the overload or narrowing the mapping.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic unresolved(Artifact endpoint, String handlerType, String handlerMethod) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("endpointId", endpoint.id());
        details.put("handlerType", handlerType == null ? "" : handlerType);
        details.put("handlerMethod", handlerMethod == null ? "" : handlerMethod);
        return new Diagnostic(DIAGNOSTIC_UNRESOLVED, DiagnosticSeverity.INFO,
                "Spring endpoint " + endpoint.id() + " could not be linked to a java.method or java.class "
                        + "(missing or conflicting handler declaration).",
                List.of(endpoint.id()), endpoint.sourceLocation(), List.of(),
                "Verify the controller's source is indexed; external/library controllers are not resolvable.",
                GENERATION_ID, PRODUCER, details);
    }

    private static String stringField(Artifact a, String field) {
        Object v = a.fields().get(field);
        return v instanceof String s && !s.isBlank() ? s : null;
    }

    /**
     * Feature 338: returns the line the endpoint artifact actually located, or {@code null} when it
     * located none. The previous shape buried a hardcoded {@code 1} here, collapsing "the parser found
     * line 1" and "nobody ever found a line" into the same {@code int}; the call site emits
     * {@link #PLACEHOLDER_LINE} for the latter, so the served values are unchanged.
     */
    private static Integer locatedFirstLine(Artifact a) {
        if (a.evidence().isEmpty()) {
            return null;
        }
        return a.evidence().get(0).lineStart();
    }
}
