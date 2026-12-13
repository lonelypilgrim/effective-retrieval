package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 273 (CG1) — a per-{@code extract()} index of project-local {@code java.method} artifacts, keyed
 * by {@code (declaringFqn, name, normalizedParamTypes)} for {@code overrides} matching, plus the per-method
 * visibility / static / package facts needed for the override gating (FR-005). Constructors are excluded by
 * construction (only {@code java.method} kinds are indexed), so a constructor never matches a super method.
 *
 * <p>{@code normalizedParamTypes} are taken from the method artifact's {@code parameterTypes} field — the
 * SAME erased/normalized form encoded in the artifact id ({@code java.method:FQN#name(P1,P2)}), so the
 * match uses no second erasure scheme.
 */
final class MethodTable {

    /** A single method's override-relevant facts. {@code declaredInInterface} captures that the method is
     *  declared by an interface — interface members are implicitly {@code public}, so the package-private
     *  cross-package override gate must NOT apply to them even when JavaParser reports no explicit modifier. */
    record Entry(String methodId, String declaringFqn, String name, List<String> normParams,
            String visibility, boolean isStatic, String packageName, boolean hasOverrideAnnotation,
            boolean declaredInInterface) {

        boolean isPrivate() {
            return "private".equals(visibility);
        }

        boolean isPackagePrivate() {
            // An interface method with no explicit modifier is implicitly public, never package-private.
            return !declaredInInterface && "package-private".equals(visibility);
        }
    }

    private final Map<String, Entry> byId;
    private final Map<String, Entry> byKey;

    private MethodTable(Map<String, Entry> byId, Map<String, Entry> byKey) {
        this.byId = byId;
        this.byKey = byKey;
    }

    static MethodTable from(List<Artifact> artifacts) {
        Set<String> interfaceFqns = new LinkedHashSet<>();
        for (Artifact artifact : artifacts) {
            if ("java.interface".equals(artifact.kind()) && artifact.qualifiedName() != null) {
                interfaceFqns.add(artifact.qualifiedName());
            }
        }
        Map<String, Entry> byId = new LinkedHashMap<>();
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (!"java.method".equals(artifact.kind())) {
                continue;
            }
            Entry entry = toEntry(artifact, interfaceFqns);
            if (entry == null) {
                continue;
            }
            byId.put(entry.methodId(), entry);
            // First-wins on a duplicate (declaringFqn, name, params) key (mirrors upstream id-dedup
            // determinism). A real corpus never has two same-id methods on one type.
            byKey.putIfAbsent(key(entry.declaringFqn(), entry.name(), entry.normParams()), entry);
        }
        return new MethodTable(byId, byKey);
    }

    private static Entry toEntry(Artifact artifact, Set<String> interfaceFqns) {
        String declaringFqn = stringField(artifact, JavaArtifactFields.CONTAINING_TYPE);
        if (declaringFqn.isBlank()) {
            return null;
        }
        String name = methodName(artifact);
        if (name == null) {
            return null;
        }
        List<String> modifiers = modifiers(artifact);
        // FR-005a: conservatively exclude compiler-synthesized bridge/synthetic methods from the override
        // table entirely (never an overrides source OR target). Source-AST parsing does not emit these in
        // practice, but a future backend could — this keeps the no-fabricated-bridge-edge guarantee explicit.
        if (modifiers.contains("synthetic") || modifiers.contains("bridge")) {
            return null;
        }
        List<String> normParams = normParams(artifact);
        String visibility = stringField(artifact, JavaArtifactFields.VISIBILITY);
        boolean isStatic = modifiers.contains("static");
        String packageName = stringField(artifact, JavaArtifactFields.PACKAGE_NAME);
        boolean hasOverride = annotations(artifact).contains("Override");
        boolean declaredInInterface = interfaceFqns.contains(declaringFqn);
        return new Entry(artifact.id(), declaringFqn, name, normParams, visibility, isStatic, packageName,
                hasOverride, declaredInInterface);
    }

    Entry entryById(String methodId) {
        return byId.get(methodId);
    }

    Entry lookup(String declaringFqn, String name, List<String> normParams) {
        return byKey.get(key(declaringFqn, name, normParams));
    }

    private static String key(String declaringFqn, String name, List<String> normParams) {
        return declaringFqn + "#" + name + "(" + String.join(",", normParams) + ")";
    }

    /** The method's simple name, from the artifact id ({@code java.method:FQN#name(...)}). */
    private static String methodName(Artifact artifact) {
        String id = artifact.id();
        int hash = id.indexOf('#');
        int paren = id.indexOf('(', hash + 1);
        if (hash < 0 || paren <= hash) {
            return null;
        }
        return id.substring(hash + 1, paren);
    }

    private static List<String> normParams(Artifact artifact) {
        Object value = artifact.fields().get(JavaArtifactFields.PARAMETER_TYPES);
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        // Fallback: parse the id's parameter segment (always present on a java.method id).
        String id = artifact.id();
        int open = id.lastIndexOf('(');
        int close = id.lastIndexOf(')');
        if (open < 0 || close <= open) {
            return List.of();
        }
        String inside = id.substring(open + 1, close);
        if (inside.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String p : inside.split(",", -1)) {
            out.add(p.trim());
        }
        return out;
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static List<String> modifiers(Artifact artifact) {
        return asStringList(artifact.fields().get(JavaArtifactFields.MODIFIERS));
    }

    private static List<String> annotations(Artifact artifact) {
        return asStringList(artifact.fields().get(JavaArtifactFields.ANNOTATIONS));
    }

    private static List<String> asStringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }
}
