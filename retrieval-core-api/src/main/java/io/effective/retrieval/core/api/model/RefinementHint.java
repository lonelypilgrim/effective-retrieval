package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record RefinementHint(
        String reason,
        Map<String, Object> suggestedPatch,
        String expectedEffect
) {
    /**
     * Feature 390 (FR-003): the largest UTF-8 length any String value in {@code suggestedPatch} may
     * have, checked recursively through List and Map values. It is a guard for the NEXT producer, not a
     * runtime branch: every shipped producer bounds its payload before construction (feature 386's
     * echo carriers, 390's {@code HintQueryTerms}), so on the live path this is never reached. 4,096
     * sits ~16x above the largest bounded output (a 256-byte term list) and ~5x below the smallest
     * measured defect payload (22,157 bytes at 10,000 query code points) — only an unbounded embed
     * of caller text can trip it, and it trips at construction, in that producer's own first test.
     */
    public static final int MAX_PATCH_STRING_BYTES = 4096;

    public RefinementHint {
        reason = NamespacedName.requireValid(reason, "reason");
        if (!SearchDiagnosticCodes.all().contains(reason)
                || SearchDiagnosticCodes.INVALID_CURSOR.equals(reason)
                || SearchDiagnosticCodes.STALE_CURSOR.equals(reason)
                || SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH.equals(reason)) {
            throw new IllegalArgumentException("reason must be a search refinement hint reason");
        }
        if (suggestedPatch == null || suggestedPatch.isEmpty()) {
            throw new IllegalArgumentException("suggestedPatch must not be empty");
        }
        for (Map.Entry<String, Object> entry : suggestedPatch.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "suggestedPatch key");
            Object value = Objects.requireNonNull(entry.getValue(), "suggestedPatch." + entry.getKey());
            requireBounded(entry.getKey(), value);
        }
        // Feature 390: INSERTION order, deliberately. Map.copyOf(...) iterates in a per-JVM salted
        // order, which made the served JSON and CLI text reorder hint payload keys on every server
        // start (found by the feature's own identity control). Producers write keys in a fixed order;
        // that order is now what the wire carries.
        suggestedPatch = Collections.unmodifiableMap(new LinkedHashMap<>(suggestedPatch));
        if (expectedEffect == null || expectedEffect.isBlank()) {
            throw new IllegalArgumentException("expectedEffect is required");
        }
        expectedEffect = expectedEffect.trim();
    }

    /**
     * Recursive through List and Map values, deliberately: the first draft inspected one level and
     * feature 390's own sweep immediately found a 208,007-code-point token riding inside
     * {@code skips[].tokenSurface} -- a String inside a Map inside a List. A nested structure is still
     * something this hint emits; its depth is not a reason to exempt it.
     */
    private static void requireBounded(String key, Object value) {
        if (value instanceof List<?> list) {
            for (Object element : list) {
                requireBounded(key, element);
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> nested : map.entrySet()) {
                requireBounded(key + "." + nested.getKey(), nested.getValue());
            }
            return;
        }
        if (value instanceof String text && text.getBytes(StandardCharsets.UTF_8).length > MAX_PATCH_STRING_BYTES) {
            throw new IllegalArgumentException("suggestedPatch." + key + " exceeds " + MAX_PATCH_STRING_BYTES
                    + " UTF-8 bytes; bound the value before constructing the hint (feature 390 FR-003)");
        }
    }
}
