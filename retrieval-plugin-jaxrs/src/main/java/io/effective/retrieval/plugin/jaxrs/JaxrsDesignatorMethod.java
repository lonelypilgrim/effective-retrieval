package io.effective.retrieval.plugin.jaxrs;

import java.util.List;

/**
 * Feature 350 (FR-002) — a method on a root resource carrying at least one HTTP-method designator.
 *
 * @param name         method name
 * @param parameterTypes parameter type text as written, mirroring {@code java.method}'s signature
 *                       format so two mapped overloads yield two distinct ids (FR-004)
 * @param pathValue    the method-level {@code @Path}, or {@code null} when the method declares none
 *                     (FR-006c: the class template alone is then the route)
 * @param verbs        the designators as written, in source order
 * @param inheritedFrom the type that actually declared the annotations, empty when the method
 *                      declared its own (FR-010b)
 */
public record JaxrsDesignatorMethod(String name, List<String> parameterTypes, JaxrsPathValue pathValue,
        List<String> verbs, String inheritedFrom, Integer beginLine, Integer endLine) {

    public JaxrsDesignatorMethod {
        parameterTypes = List.copyOf(parameterTypes);
        verbs = List.copyOf(verbs);
        inheritedFrom = inheritedFrom == null ? "" : inheritedFrom;
    }

    /** {@code <name>(<paramType>,<paramType>...)} — the {@code java.method} signature format. */
    public String signature() {
        return name + "(" + String.join(",", parameterTypes) + ")";
    }
}
