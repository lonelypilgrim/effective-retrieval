package io.effective.retrieval.plugin.springdata;

import java.util.List;
import java.util.Map;

/**
 * Feature 154 (C2/I-5/M-1) — resolves an entity type argument to a fully-qualified name against the
 * java-source {@code imports} shape (a {@code Map} keyed {@code normal}/{@code static}/{@code wildcard}
 * with FLAT FQN lists). Resolution = strip generics → simple name → scan {@code normal} for a
 * {@code .SimpleName} suffix → else same-package fallback. A wildcard-only package or two same-simple-name
 * {@code normal} candidates are genuinely ambiguous and yield UNRESOLVED — NEVER a guessed FQN.
 *
 * <p>Wildcard shape (M-1): the {@code wildcard} list mixes static and non-static wildcards — a non-static
 * package wildcard is bare {@code <pkg>.*}, a static wildcard is the SAME element prefixed {@code "static "}.
 * An entity is never static-wildcard-imported, so this resolver scans ONLY the non-{@code "static "}-prefixed
 * {@code <pkg>.*} entries.
 */
final class EntityFqnResolver {

    private EntityFqnResolver() {
    }

    record Resolution(String fqn, String diagnosticCode) {
        static Resolution resolved(String fqn) {
            return new Resolution(fqn, null);
        }

        static Resolution unresolved() {
            return new Resolution(null, SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
        }

        boolean resolved() {
            return fqn != null;
        }
    }

    static Resolution resolve(String typeArgument, Map<String, List<String>> imports, String declaringPackage) {
        String simpleName = GenericTypeArgSplitter.simpleName(typeArgument == null ? "" : typeArgument);
        if (simpleName.isBlank()) {
            return Resolution.unresolved();
        }
        // Already fully-qualified (contains a dot in the raw head)?
        String raw = GenericTypeArgSplitter.rawTypeName(typeArgument == null ? "" : typeArgument);
        if (raw.contains(".")) {
            return Resolution.resolved(raw);
        }

        List<String> normal = list(imports, "normal");
        List<String> normalMatches = normal.stream()
                .filter(fqn -> hasSimpleNameSuffix(fqn, simpleName))
                .distinct()
                .toList();
        if (normalMatches.size() > 1) {
            return Resolution.unresolved(); // two same-simple-name candidates → ambiguous (no guess)
        }
        if (normalMatches.size() == 1) {
            return Resolution.resolved(normalMatches.get(0));
        }

        // No normal import: a matching NON-static wildcard makes the entity genuinely ambiguous.
        boolean nonStaticWildcardPresent = list(imports, "wildcard").stream()
                .anyMatch(entry -> !entry.startsWith("static "));
        if (nonStaticWildcardPresent) {
            return Resolution.unresolved();
        }

        // Same-package fallback (only when no wildcard could supply it and a package is known).
        if (declaringPackage != null && !declaringPackage.isBlank()) {
            return Resolution.resolved(declaringPackage + "." + simpleName);
        }
        return Resolution.unresolved();
    }

    private static boolean hasSimpleNameSuffix(String fqn, String simpleName) {
        return fqn.equals(simpleName) || fqn.endsWith("." + simpleName);
    }

    @SuppressWarnings("unchecked")
    private static List<String> list(Map<String, List<String>> imports, String key) {
        if (imports == null) {
            return List.of();
        }
        Object value = imports.get(key);
        return value instanceof List<?> ? (List<String>) value : List.of();
    }
}
