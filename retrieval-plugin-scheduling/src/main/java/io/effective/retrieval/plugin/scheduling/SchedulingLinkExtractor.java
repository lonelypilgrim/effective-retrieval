package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Feature 158 (FR-007, US1) — emits the {@code scheduling.runs} link from each scheduling entrypoint to the
 * {@code java.method} that runs (the annotated method for {@code @Scheduled}; the {@code execute} method for
 * a Quartz job). Resolution reuses the 150 ladder + 084 inferred-honesty over the plugin's OWN
 * {@link SchedulingMethodIndex}:
 *
 * <ol>
 *   <li><b>1</b> matching {@code java.method} → EXACT.</li>
 *   <li><b>≥2</b> candidates → EXACT to the deterministic lexicographically-smallest id +
 *       {@code scheduling.target_ambiguous} (WARN).</li>
 *   <li><b>0</b> methods but the class is indexed → INFERRED {@code java.class} fallback.</li>
 *   <li><b>0</b> methods, class not indexed → NO link + {@code scheduling.target_unresolved} (INFO).</li>
 * </ol>
 *
 * <p>NEVER a wrong-signature EXACT and NEVER a HEURISTIC scheduling link. A placeholder schedule does NOT
 * downgrade the self link — it stays EXACT (the annotated method is still the method that runs).
 */
public class SchedulingLinkExtractor {

    static final String PRODUCER = "scheduling";
    static final String LINK_TYPE = "scheduling.runs";
    private static final String GENERATION_ID = "graph-1";

    public List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(artifacts);
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            String kind = artifact.kind();
            String targetType;
            String targetMethod;
            if (ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD.equals(kind)) {
                targetType = stringField(artifact, "targetType");
                targetMethod = stringField(artifact, "targetMethod");
            } else if (ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB.equals(kind)) {
                targetType = stringField(artifact, "jobClass");
                targetMethod = stringField(artifact, "executeMethod");
            } else {
                continue;
            }
            if (targetType == null || targetMethod == null) {
                sink.accept(unresolved(artifact, targetType, targetMethod));
                continue;
            }
            List<Artifact> methods = index.methodsFor(targetType, targetMethod);
            if (methods.size() == 1) {
                links.add(link(artifact, methods.get(0), Confidence.EXACT,
                        "Scheduled entrypoint runs method " + methods.get(0).qualifiedName()));
                continue;
            }
            if (methods.size() >= 2) {
                Artifact picked = methods.get(0); // already sorted by id (lexicographically smallest).
                List<String> rejected = methods.stream().skip(1).map(Artifact::id).toList();
                sink.accept(ambiguous(artifact, picked.id(), rejected, methods.size()));
                links.add(link(artifact, picked, Confidence.EXACT,
                        "Scheduled entrypoint runs method " + picked.qualifiedName() + " (overload pick)"));
                continue;
            }
            Optional<Artifact> type = index.typeByQualifiedName(targetType);
            if (type.isPresent()) {
                links.add(link(artifact, type.get(), Confidence.INFERRED,
                        "Scheduled entrypoint target class (method signature not resolved)"));
                continue;
            }
            sink.accept(unresolved(artifact, targetType, targetMethod));
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private Link link(Artifact entrypoint, Artifact target, Confidence confidence, String reason) {
        int line = firstLine(entrypoint);
        Evidence evidence = new Evidence(PRODUCER, entrypoint.sourceLocation(), line, line, "", reason,
                confidence, EvidencePrecision.PARTIAL_LINE);
        String id = entrypoint.id() + ":" + LINK_TYPE + ":" + target.id();
        return new Link(id, entrypoint.id(), target.id(), LINK_TYPE, confidence, reason, Map.of(),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic ambiguous(Artifact entrypoint, String pickedId, List<String> rejected, int candidateCount) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entrypointId", entrypoint.id());
        details.put("pickedMethodId", pickedId);
        details.put("rejectedMethodIds", rejected);
        details.put("resolutionStrategy", "lexicographically-smallest-id");
        details.put("candidateCount", candidateCount);
        return new Diagnostic(SchedulingDiagnosticCodes.TARGET_AMBIGUOUS,
                DiagnosticSeverity.WARN,
                "Multiple method overloads match this scheduled entrypoint; picked the "
                        + "lexicographically-smallest signature.",
                List.of(entrypoint.id()), entrypoint.sourceLocation(), List.of(),
                "Disambiguate by removing the overload.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic unresolved(Artifact entrypoint, String targetType, String targetMethod) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entrypointId", entrypoint.id());
        details.put("targetType", targetType == null ? "" : targetType);
        details.put("targetMethod", targetMethod == null ? "" : targetMethod);
        return new Diagnostic(SchedulingDiagnosticCodes.TARGET_UNRESOLVED,
                DiagnosticSeverity.INFO,
                "Scheduled entrypoint " + entrypoint.id() + " could not be linked to a java.method or "
                        + "java.class (target type/method not indexed).",
                List.of(entrypoint.id()), entrypoint.sourceLocation(), List.of(),
                "Verify the target's source is indexed; external/library jobs are not resolvable.",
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
