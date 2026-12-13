package io.effective.retrieval.core.api.model.structural;

/**
 * Feature 272 — how a declared structural attribute's value is matched by a query leaf.
 *
 * <ul>
 *   <li>{@link #GLOB} — the leaf value is a glob ({@code *}/{@code ?}); compiles to a
 *       {@code WildcardQuery} (or a {@code TermQuery} when the value carries no metacharacter).</li>
 *   <li>{@link #EXACT} — the leaf value must equal the stored value literally; a glob metacharacter
 *       on an {@code EXACT} attribute is a validation error ({@code glob_on_exact_attribute}).</li>
 * </ul>
 */
public enum MatchStyle {
    GLOB,
    EXACT
}
