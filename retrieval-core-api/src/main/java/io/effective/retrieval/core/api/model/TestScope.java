package io.effective.retrieval.core.api.model;

/**
 * Feature 091a: the production/test source-scope query filter.
 *
 * <p>{@code PROD} keeps only artifacts whose index-time {@code testScope} keyword field is
 * {@code "false"}; {@code TEST} keeps only {@code "true"}; {@code ANY} (the default) applies no
 * scope clause. {@link #parse(String)} collapses any unrecognized or blank value to {@link #ANY}
 * so the search still succeeds — the MCP/CLI boundary is responsible for emitting the
 * {@code search.invalid_test_scope} diagnostic, because once the value is mapped to ANY the
 * service can no longer distinguish ANY-by-default from ANY-by-invalid (Gate-1 C3).
 */
public enum TestScope {
    PROD,
    TEST,
    ANY;

    /**
     * Maps a raw value (case-insensitive, trimmed) to a scope; null, blank, or unknown ⇒ {@link #ANY}.
     */
    public static TestScope parse(String raw) {
        if (raw == null) {
            return ANY;
        }
        String normalized = raw.trim();
        if (normalized.isEmpty()) {
            return ANY;
        }
        return switch (normalized.toUpperCase()) {
            case "PROD" -> PROD;
            case "TEST" -> TEST;
            case "ANY" -> ANY;
            default -> ANY;
        };
    }

    /**
     * True when {@code raw} is a non-blank value that does NOT name a known scope — the signal the
     * MCP/CLI boundary uses to emit the {@code search.invalid_test_scope} warning (C3). A null or
     * blank value is NOT invalid (it is simply the ANY default).
     */
    public static boolean isInvalid(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return false;
        }
        return switch (raw.trim().toUpperCase()) {
            case "PROD", "TEST", "ANY" -> false;
            default -> true;
        };
    }
}
