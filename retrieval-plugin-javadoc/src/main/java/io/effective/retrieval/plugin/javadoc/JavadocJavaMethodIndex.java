package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 160 (research R4, FR-009/FR-010) — the plugin's OWN in-memory index over the passed-in
 * artifact snapshot, mirroring {@code SchedulingMethodIndex.from(artifacts)} so the plugin needs NO
 * runtime dependency on {@code retrieval-plugin-java-source}. It indexes {@code java.method} by the
 * NORMALIZED erased key {@code (dotted FQN, name, arity, ordered final-segment param list)} and
 * {@code java.class}/interface/enum/record by dotted FQN.
 *
 * <p>The Javadoc anchor side and the {@code java.method} source-param side are both normalized by the
 * SAME {@link JavadocParamNormalizer} so the keys match across the source-vs-anchor param mismatch.
 */
final class JavadocJavaMethodIndex {

    private static final List<String> TYPE_KINDS =
            List.of("java.class", "java.interface", "java.record", "java.enum");

    private final Map<String, List<Artifact>> methodsByKey;
    private final Map<String, List<Artifact>> typesByFqn;

    private JavadocJavaMethodIndex(Map<String, List<Artifact>> methodsByKey,
            Map<String, List<Artifact>> typesByFqn) {
        this.methodsByKey = methodsByKey;
        this.typesByFqn = typesByFqn;
    }

    static JavadocJavaMethodIndex from(List<Artifact> artifacts) {
        Map<String, List<Artifact>> methods = new LinkedHashMap<>();
        Map<String, List<Artifact>> types = new LinkedHashMap<>();
        for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
            String kind = artifact.kind();
            if ("java.method".equals(kind)) {
                String key = methodKeyFromQualifiedName(artifact.qualifiedName());
                if (key != null) {
                    methods.computeIfAbsent(key, k -> new ArrayList<>()).add(artifact);
                }
            } else if (TYPE_KINDS.contains(kind)) {
                String fqn = artifact.qualifiedName();
                if (fqn != null && !fqn.isBlank()) {
                    types.computeIfAbsent(fqn.replace('$', '.'), k -> new ArrayList<>()).add(artifact);
                }
            }
        }
        methods.replaceAll((k, v) -> v.stream().sorted(Comparator.comparing(Artifact::id)).toList());
        types.replaceAll((k, v) -> v.stream().sorted(Comparator.comparing(Artifact::id)).toList());
        return new JavadocJavaMethodIndex(methods, types);
    }

    /** Deterministically id-sorted {@code java.method} candidates for the erased key (size 0/1/&gt;1). */
    List<Artifact> methodsFor(String key) {
        if (key == null) {
            return List.of();
        }
        return methodsByKey.getOrDefault(key, List.of());
    }

    /** The unique {@code java.class}/interface/enum/record for a dotted FQN, when present and unique. */
    Optional<Artifact> typeByFqn(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return Optional.empty();
        }
        List<Artifact> candidates = typesByFqn.getOrDefault(fqn.replace('$', '.'), List.of());
        return candidates.size() == 1 ? Optional.of(candidates.get(0)) : Optional.empty();
    }

    /** Build the erased lookup key for a Javadoc method side from the dotted FQN, name, and raw params. */
    static String methodKey(String dottedFqn, String name, List<String> rawParamTypes) {
        List<String> normalized = new ArrayList<>();
        for (String raw : rawParamTypes) {
            normalized.add(JavadocParamNormalizer.normalize(raw));
        }
        return dottedFqn + "#" + name + "(" + String.join(",", normalized) + ")";
    }

    /**
     * Build the erased key from a {@code java.method} qualifiedName {@code <FQCN>#<name>(<sourceParams>)}
     * by normalizing each SOURCE param the SAME way as the Javadoc anchor side.
     */
    static String methodKeyFromQualifiedName(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        int hash = qualifiedName.indexOf('#');
        int paren = qualifiedName.indexOf('(', hash + 1);
        if (hash < 0 || paren < 0 || !qualifiedName.endsWith(")")) {
            return null;
        }
        String fqn = qualifiedName.substring(0, hash).replace('$', '.');
        String name = qualifiedName.substring(hash + 1, paren);
        String inside = qualifiedName.substring(paren + 1, qualifiedName.length() - 1).trim();
        List<String> rawParams = inside.isEmpty() ? List.of() : splitTopLevel(inside);
        return methodKey(fqn, name, rawParams);
    }

    private static List<String> splitTopLevel(String inside) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            }
            if (c == ',' && depth == 0) {
                parts.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            parts.add(cur.toString().trim());
        }
        return parts;
    }
}
