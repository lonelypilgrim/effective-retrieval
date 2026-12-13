package io.effective.retrieval.core.api.model;

import java.util.Objects;
import java.util.regex.Pattern;

public record NamespacedName(String value) {
    private static final Pattern VALID = Pattern.compile("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)*");

    public NamespacedName {
        value = requireValid(value, "namespaced value");
    }

    public static String requireValid(String value, String label) {
        String candidate = Objects.requireNonNull(value, label).trim();
        if (!VALID.matcher(candidate).matches()) {
            throw new IllegalArgumentException(label + " must be a namespaced lower-case value: " + value);
        }
        return candidate;
    }
}
