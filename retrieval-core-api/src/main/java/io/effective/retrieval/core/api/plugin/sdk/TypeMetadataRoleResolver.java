package io.effective.retrieval.core.api.plugin.sdk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 116 — a GENERIC plugin-SDK helper for framework-pattern role classification of Java TYPE
 * artifacts. It carries NO framework knowledge of its own: it only (a) reads the standard Java type
 * fields the {@code java-source} extractor records ({@code annotations}/{@code imports}/{@code superclass}/
 * {@code interfaces}) and (b) resolves an ambiguous annotation SIMPLE name to a framework FQN using the
 * type's imports. Each framework plugin supplies its own catalog of FQNs/simple names; this helper does
 * the generic field-reading and import-resolution so every framework plugin does not re-implement it.
 *
 * <p>"Ambiguous" simple names (e.g. {@code Service}, {@code Path}) must be backed by an import that
 * resolves to the framework FQN; "distinctive" names (e.g. {@code RestController}) may match by simple
 * name alone — that policy lives in the calling plugin's catalog, not here.
 */
public final class TypeMetadataRoleResolver {

    private TypeMetadataRoleResolver() {
    }

    /** Read a {@code List<String>} field, tolerating null / non-list / non-string entries. */
    public static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof String s) {
                result.add(s);
            }
        }
        return result;
    }

    /** Read one bucket ({@code normal}/{@code static}/{@code wildcard}) of the {@code imports} field. */
    @SuppressWarnings("unchecked")
    public static List<String> importList(Object importsField, String bucket) {
        if (!(importsField instanceof Map<?, ?> map)) {
            return List.of();
        }
        return stringList(((Map<String, Object>) map).get(bucket));
    }

    /** Strip generics + take the simple (last-segment) name of a (possibly qualified) type/annotation. */
    public static String simpleName(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        int generic = trimmed.indexOf('<');
        if (generic >= 0) {
            trimmed = trimmed.substring(0, generic);
        }
        int dot = trimmed.lastIndexOf('.');
        return dot < 0 ? trimmed : trimmed.substring(dot + 1);
    }

    /**
     * True iff the type's imports resolve {@code simpleName} to the framework FQN {@code fqnFragment}:
     * an explicit import that ends with the fragment AND the simple name, or a wildcard import of the
     * fragment's declaring package. A wrong-package import (e.g. {@code com.acme.annotations.Service}
     * for the Spring {@code org.springframework.stereotype.Service} fragment, or {@code java.nio.file.Path}
     * for a JAX-RS {@code ws.rs.Path} fragment) does NOT resolve.
     */
    public static boolean resolvesToFramework(String simpleName, String fqnFragment,
            List<String> normalImports, List<String> wildcardImports) {
        List<String> normal = normalImports == null ? List.of() : normalImports;
        List<String> wildcard = wildcardImports == null ? List.of() : wildcardImports;
        for (String imported : normal) {
            if (imported == null) {
                continue;
            }
            if ((imported.equals(fqnFragment) || imported.endsWith("." + fqnFragment)
                    || imported.endsWith(fqnFragment))
                    && imported.endsWith(simpleName) && imported.contains(fqnFragment)) {
                return true;
            }
        }
        String declaringPackage = fqnFragment.contains(".")
                ? fqnFragment.substring(0, fqnFragment.lastIndexOf('.'))
                : fqnFragment;
        for (String wild : wildcard) {
            if (wild == null) {
                continue;
            }
            if (wild.equals(declaringPackage) || wild.endsWith("." + declaringPackage)
                    || wild.endsWith(declaringPackage)) {
                return true;
            }
        }
        return false;
    }
}
