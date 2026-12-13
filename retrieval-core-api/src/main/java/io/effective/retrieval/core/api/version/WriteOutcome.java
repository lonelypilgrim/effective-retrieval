package io.effective.retrieval.core.api.version;

/**
 * Feature 122 (FR-003a): the result of a conflict-aware store write — first write installs; a
 * same-band write is idempotent; a different-band write promotes the key to CONFLICT (AMBIGUOUS).
 */
public enum WriteOutcome {
    INSTALLED,
    IDEMPOTENT,
    AMBIGUOUS
}
