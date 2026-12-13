package io.effective.retrieval.plugin.springdata;

import java.util.List;
import java.util.Map;

/**
 * Feature 154 — the parsed HEADER of one interface declaration, the unit the substitution core walks.
 * Carries ONLY the fields the resolver consumes: the {@code extends}-clause type strings (generics
 * preserved — the binding lives here, C-1), the java-source-shaped {@code imports} map, the type-level
 * annotation simple names, the per-annotation member→value map (for {@code @RepositoryDefinition}'s
 * {@code domainClass}, L-2), the declared type-parameter NAMES (positional substitution targets), the
 * declaring package (same-package fallback), and {@code testScope} (which root it came from, C-2).
 */
record InterfaceHeader(
        String fqn,
        List<String> extendsTypes,
        Map<String, List<String>> imports,
        List<String> annotations,
        Map<String, Map<String, String>> annotationValues,
        List<String> typeParameterNames,
        String declaringPackage,
        boolean testScope
) {
    InterfaceHeader {
        extendsTypes = List.copyOf(extendsTypes == null ? List.of() : extendsTypes);
        imports = imports == null ? Map.of() : Map.copyOf(imports);
        annotations = List.copyOf(annotations == null ? List.of() : annotations);
        annotationValues = annotationValues == null ? Map.of() : Map.copyOf(annotationValues);
        typeParameterNames = List.copyOf(typeParameterNames == null ? List.of() : typeParameterNames);
        declaringPackage = declaringPackage == null ? "" : declaringPackage;
    }
}
