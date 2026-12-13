package io.effective.retrieval.core.runtime.index;

public enum AsyncIndexState {
    ACCEPTED,
    RUNNING,
    SUCCEEDED,
    REUSED,
    FAILED,
    STALE_LOCK,
    NOT_INDEXED,
    INCOMPATIBLE
}
