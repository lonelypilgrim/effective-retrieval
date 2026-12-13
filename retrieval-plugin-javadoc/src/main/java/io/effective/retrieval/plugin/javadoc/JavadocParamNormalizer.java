package io.effective.retrieval.plugin.javadoc;

/**
 * Feature 160 (research R4, FR-003/FR-009) — the SINGLE pinned param-type normalization, applied
 * IDENTICALLY to the Javadoc-anchor side and the {@code java.method} source-param side so the
 * resolution key matches. Kept its own class so both sides provably call the same code.
 *
 * <p>Algorithm (final-simple-segment):
 * <ol>
 *   <li>Drop generics — delete from the first {@code <} to the matching final {@code >}
 *       ({@code List<Patient>}→{@code List}, {@code Map<String,Object>}→{@code Map}).</li>
 *   <li>Normalize the binary nested separator {@code $}→{@code .}
 *       ({@code Outer$Inner}→{@code Outer.Inner}).</li>
 *   <li>Take the FINAL dotted segment as the simple type name — the substring after the LAST {@code .}
 *       ({@code java.util.List}→{@code List}; {@code org.example.Outer.Inner}→{@code Inner};
 *       {@code Outer.Inner}→{@code Inner}; {@code String}→{@code String}).</li>
 *   <li>Preserve the ACTUAL array dimension count: trailing {@code []} groups and varargs {@code ...}
 *       (varargs = exactly ONE dimension) — {@code int[][]}→{@code int[][]};
 *       {@code java.lang.String[]}→{@code String[]}; {@code String...}→{@code String[]}.</li>
 *   <li>Primitives pass through unchanged (no dot → step 3 is a no-op).</li>
 * </ol>
 */
final class JavadocParamNormalizer {

    private JavadocParamNormalizer() {
    }

    /**
     * Normalize one raw param-type string (from a Javadoc anchor OR a {@code java.method} source param)
     * to its final-simple-segment form with the actual array dimension count preserved.
     */
    static String normalize(String rawType) {
        if (rawType == null) {
            return "";
        }
        String type = rawType.trim();
        if (type.isEmpty()) {
            return "";
        }
        // Step 4 (count): record array/varargs dimensions BEFORE element handling so generics inside
        // the element do not interfere. Varargs is exactly one dimension.
        int dimensions = 0;
        if (type.endsWith("...")) {
            dimensions = 1;
            type = type.substring(0, type.length() - 3).trim();
        }
        while (type.endsWith("[]")) {
            dimensions++;
            type = type.substring(0, type.length() - 2).trim();
        }
        // Step 1: drop generics (everything from the first '<' to the end — the matching '>' and any
        // trailing array brackets were already stripped above for the array case; for a generic
        // non-array the '>' is the last meaningful char).
        int generic = type.indexOf('<');
        if (generic >= 0) {
            type = type.substring(0, generic).trim();
        }
        // Step 2: binary nested separator $ -> .
        type = type.replace('$', '.');
        // Step 3: final dotted segment.
        int lastDot = type.lastIndexOf('.');
        if (lastDot >= 0 && lastDot < type.length() - 1) {
            type = type.substring(lastDot + 1);
        }
        // Re-append the preserved dimensions.
        StringBuilder result = new StringBuilder(type);
        for (int i = 0; i < dimensions; i++) {
            result.append("[]");
        }
        return result.toString();
    }
}
