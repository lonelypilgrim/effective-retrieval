package io.effective.retrieval.plugin.springdata;

import java.util.List;

/** Feature 154 — tiny accessors over a header's {@code imports} map (java-source normal/static/wildcard). */
final class EntityImports {

    private EntityImports() {
    }

    @SuppressWarnings("unchecked")
    static List<String> normal(InterfaceHeader header) {
        Object value = header.imports().get("normal");
        return value instanceof List<?> ? (List<String>) value : List.of();
    }
}
