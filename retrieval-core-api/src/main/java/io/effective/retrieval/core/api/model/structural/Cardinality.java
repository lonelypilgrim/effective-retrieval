package io.effective.retrieval.core.api.model.structural;

/**
 * Feature 272 — the cardinality of a declared structural attribute's value.
 *
 * <ul>
 *   <li>{@link #SINGLE} — a single string-able scalar (indexed as one {@code attr.<key>} field).</li>
 *   <li>{@link #MULTI} — a {@code Collection} of string-able scalars (indexed as one
 *       {@code attr.<key>} field per element; matched any-match).</li>
 * </ul>
 */
public enum Cardinality {
    SINGLE,
    MULTI
}
