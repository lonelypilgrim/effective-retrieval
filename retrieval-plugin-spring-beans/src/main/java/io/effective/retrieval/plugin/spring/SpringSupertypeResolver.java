package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 201 — impl-context supertype qualification for supertype-typed {@code @Autowired} injection.
 *
 * <p>A bean's implementation {@code java.class} artifact carries its DIRECT declared interfaces and DIRECT
 * superclass as SIMPLE names ({@link JavaArtifactFields#INTERFACES} / {@link JavaArtifactFields#SUPERCLASS}),
 * plus the qualifying context ({@link JavaArtifactFields#IMPORTS} / {@link JavaArtifactFields#PACKAGE_NAME}).
 * This helper qualifies each declared supertype simple name to a fully-qualified candidate using the IMPL's
 * OWN import/package context — NOT the injection point's {@code FileContext} (Decision 3 / FR-003). It mirrors
 * the forward direction of {@code JavaCallProjectIndex.implementorImplements} (package-private to java-source,
 * so re-implemented here, not imported).
 *
 * <p>Output candidates are the impl's possible supertype FQCNs; the caller ({@link SpringBeanIndex}) gates each
 * against the set of INDEXED java types so a simple-name collision with an unindexed type never mints a false
 * key (the FR-003 soundness gate). DIRECT interfaces + DIRECT superclass only (v1 bound, SC-006).
 */
final class SpringSupertypeResolver {

    private SpringSupertypeResolver() {
    }

    /**
     * The fully-qualified candidate names for {@code implType}'s DIRECT declared interfaces and DIRECT
     * superclass, qualified in the impl's own import/package context. Deduplicated, order-preserving.
     */
    static List<String> directSupertypeCandidates(Artifact implType) {
        if (implType == null) {
            return List.of();
        }
        String implPackage = stringField(implType, JavaArtifactFields.PACKAGE_NAME);
        Imports imports = imports(implType);
        Set<String> candidates = new LinkedHashSet<>();
        for (String simpleOrFqn : interfaceNames(implType)) {
            candidates.addAll(qualify(simpleOrFqn, implPackage, imports));
        }
        String superclass = stringField(implType, JavaArtifactFields.SUPERCLASS);
        if (!superclass.isBlank()) {
            candidates.addAll(qualify(superclass, implPackage, imports));
        }
        return List.copyOf(candidates);
    }

    /**
     * Qualify a single declared supertype name (simple or already-qualified) to its candidate FQCNs using the
     * impl's own context. Generic arguments are erased first ({@code Foo<T>} -> {@code Foo}); an already-dotted
     * name is taken verbatim (it is already an FQN). For a simple name, the candidates are (in order): an
     * explicit normal import ending {@code .Simple}; the impl's same package; each wildcard-import package.
     */
    private static List<String> qualify(String declared, String implPackage, Imports imports) {
        String erased = eraseGenericArguments(declared);
        if (erased.isBlank()) {
            return List.of();
        }
        if (erased.contains(".")) {
            return List.of(erased);
        }
        List<String> result = new ArrayList<>();
        for (String normal : imports.normal()) {
            if (normal.endsWith("." + erased)) {
                result.add(normal);
            }
        }
        if (!implPackage.isBlank()) {
            result.add(implPackage + "." + erased);
        }
        for (String wildcardPackage : imports.wildcardPackages()) {
            result.add(wildcardPackage + "." + erased);
        }
        return result;
    }

    private static List<String> interfaceNames(Artifact artifact) {
        if (artifact.fields().get(JavaArtifactFields.INTERFACES) instanceof List<?> interfaces) {
            return interfaces.stream()
                    .map(String::valueOf)
                    .filter(name -> !name.isBlank())
                    .toList();
        }
        return List.of();
    }

    private static Imports imports(Artifact artifact) {
        if (artifact.fields().get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> map) {
            List<String> normal = asStringList(map.get("normal"));
            List<String> wildcardPackages = new ArrayList<>();
            for (String wildcard : asStringList(map.get("wildcard"))) {
                // wildcard entries carry a trailing ".*" and a static one is prefixed "static "; a type-import
                // wildcard is "com.x.*" -> package "com.x". Static wildcards never import a type, so skip them.
                if (wildcard.startsWith("static ")) {
                    continue;
                }
                if (wildcard.endsWith(".*")) {
                    wildcardPackages.add(wildcard.substring(0, wildcard.length() - 2));
                }
            }
            return new Imports(normal, wildcardPackages);
        }
        return new Imports(List.of(), List.of());
    }

    private static List<String> asStringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** Erase generic arguments and array/varargs markers: {@code JpaRepository<T,ID>} -> {@code JpaRepository}. */
    static String eraseGenericArguments(String type) {
        if (type == null) {
            return "";
        }
        String normalized = type.trim().replaceAll("\\s+", " ");
        StringBuilder result = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0) {
                result.append(ch);
            }
        }
        return result.toString().replace("[]", "").replace("...", "").trim();
    }

    private record Imports(List<String> normal, List<String> wildcardPackages) {
        private Imports {
            normal = List.copyOf(normal == null ? List.of() : normal);
            wildcardPackages = List.copyOf(wildcardPackages == null ? List.of() : wildcardPackages);
        }
    }
}
