package io.effective.retrieval.core.api.version;

/**
 * Feature 122: the outcome of a {@link FrameworkSelectionStore#resolve} call plus the store's
 * CURRENT decision for that key after the write. The caller inspects {@code outcome} to decide
 * whether to emit a budgeted ambiguity diagnostic (AMBIGUOUS).
 */
public record WriteResult(WriteOutcome outcome, FrameworkSelection current) {
    public WriteResult {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome is required");
        }
        if (current == null) {
            throw new IllegalArgumentException("current is required");
        }
    }
}
