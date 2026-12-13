package io.effective.retrieval.graph.snapshot;

/**
 * Deterministic failure type raised by {@link GraphSnapshotStore#load} when the
 * streaming parser encounters malformed or truncated JSON. Guarantees that no
 * partially-constructed {@code GraphSnapshot} escapes the loader on parse
 * failure (feature 054 FR-008b / SC-011).
 *
 * <p>Unchecked ({@code RuntimeException}) to preserve the legacy
 * {@code GraphSnapshotStore.load(Path)} signature (which threw
 * {@code IllegalStateException}). Spec FR-008b permits a project-defined
 * exception type; matching the existing unchecked-throw contract avoids a
 * breaking signature change on every caller.
 */
public class GraphSnapshotLoadException extends RuntimeException {

    public GraphSnapshotLoadException(String message) {
        super(message);
    }

    public GraphSnapshotLoadException(String message, Throwable cause) {
        super(message, cause);
    }
}
