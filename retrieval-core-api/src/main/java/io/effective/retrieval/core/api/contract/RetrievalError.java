package io.effective.retrieval.core.api.contract;

import java.util.Map;

/**
 * First-class error block carried by {@link RetrievalEnvelope}.
 *
 * <p>Feature 129 adds {@code hint} and {@code retryable} to the existing
 * {@code code}/{@code message}/{@code details} triple.</p>
 *
 * <ul>
 *   <li>{@code code} — stable machine-readable error code (registered in SchemaRegistry).</li>
 *   <li>{@code message} — human-readable description.</li>
 *   <li>{@code hint} — actionable, project-agnostic instruction (nullable).</li>
 *   <li>{@code retryable} — {@code true} iff retrying the same call without changing input
 *       could plausibly succeed (e.g. indexing in progress); {@code false} for permanent
 *       errors (not-found, invalid parameter, permanently-not-indexed).</li>
 *   <li>{@code details} — supplementary key/value context.</li>
 * </ul>
 */
public record RetrievalError(String code, String message, String hint, boolean retryable, Map<String, Object> details) {
    public RetrievalError {
        details = Map.copyOf(details == null ? Map.of() : details);
    }
}
