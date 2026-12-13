package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 158 (research D3) — the plugin's OWN lightweight {@code (FQCN, methodName) → java.method} index,
 * built over the passed-in artifact snapshot the coordinator already produced. It mirrors the two
 * {@code SpringBeanIndex} lookups the {@code scheduling.runs} resolution needs
 * ({@code methodsFor(...)} / {@code typeByQualifiedName(...)}) so the plugin needs NO runtime dependency on
 * {@code retrieval-plugin-java-source} — the generic {@code java.method}/{@code java.class} graph data is
 * already in the artifact list.
 *
 * <p>The contract it consumes is the generic {@code java.method} {@code qualifiedName} shape
 * {@code <FQCN>#<name>(<paramType>,...)} and the {@code java.class}/interface/enum/record kinds — a
 * java-source field-rename breaks the consumed-field contract test LOUDLY.
 */
final class SchedulingMethodIndex {

    private final Map<String, List<Artifact>> javaArtifactsByQualifiedName;

    private SchedulingMethodIndex(Map<String, List<Artifact>> javaArtifactsByQualifiedName) {
        Map<String, List<Artifact>> copy = new LinkedHashMap<>();
        javaArtifactsByQualifiedName.forEach((key, value) -> copy.put(key, List.copyOf(value)));
        this.javaArtifactsByQualifiedName = Map.copyOf(copy);
    }

    static SchedulingMethodIndex from(List<Artifact> artifacts) {
        Map<String, List<Artifact>> byQualifiedName = new LinkedHashMap<>();
        for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
            if (artifact.kind().startsWith("java.")) {
                add(byQualifiedName, artifact.qualifiedName(), artifact);
            }
        }
        byQualifiedName.replaceAll((key, value) ->
                value.stream().sorted(Comparator.comparing(Artifact::id)).toList());
        return new SchedulingMethodIndex(byQualifiedName);
    }

    /**
     * The {@code java.method} artifacts declared on {@code declaringTypeFqcn} whose method name is
     * {@code methodName}, deterministically sorted by id (mirrors {@code SpringBeanIndex.methodsFor}). The
     * caller decides EXACT-when-unique vs the ambiguous/inferred fallback.
     */
    List<Artifact> methodsFor(String declaringTypeFqcn, String methodName) {
        if (declaringTypeFqcn == null || declaringTypeFqcn.isBlank()
                || methodName == null || methodName.isBlank()) {
            return List.of();
        }
        String prefix = declaringTypeFqcn + "#" + methodName + "(";
        return javaArtifactsByQualifiedName.values().stream()
                .flatMap(List::stream)
                .filter(artifact -> "java.method".equals(artifact.kind()))
                .filter(artifact -> artifact.qualifiedName().startsWith(prefix))
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
    }

    /**
     * The indexed {@code java.class}/interface/enum/record artifact for an exact FQCN, when present and
     * unique (mirrors {@code SpringBeanIndex.typeByQualifiedName}). Used for the INFERRED
     * {@code scheduling.runs → java.class} fallback.
     */
    Optional<Artifact> typeByQualifiedName(String fqcn) {
        if (fqcn == null || fqcn.isBlank()) {
            return Optional.empty();
        }
        List<Artifact> candidates = javaArtifactsByQualifiedName.getOrDefault(fqcn, List.of()).stream()
                .filter(SchedulingMethodIndex::isJavaType)
                .toList();
        return candidates.size() == 1 ? Optional.of(candidates.get(0)) : Optional.empty();
    }

    private static boolean isJavaType(Artifact artifact) {
        return List.of("java.class", "java.interface", "java.record", "java.enum").contains(artifact.kind());
    }

    private static void add(Map<String, List<Artifact>> map, String key, Artifact artifact) {
        if (key == null || key.isBlank()) {
            return;
        }
        map.computeIfAbsent(key, ignored -> new ArrayList<>()).add(artifact);
    }
}
