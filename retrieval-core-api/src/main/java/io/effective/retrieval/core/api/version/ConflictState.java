package io.effective.retrieval.core.api.version;

/**
 * Feature 122: whether a decision key holds a single decided/unknown band ({@code NONE}) or two
 * disagreeing bands ({@code CONFLICT}). A key promotes to {@code CONFLICT} when a same-scope
 * disagreement is seen (FR-003a) or when a cross-id dedup conflict survivor is stamped (FR-012).
 */
public enum ConflictState {
    NONE,
    CONFLICT
}
