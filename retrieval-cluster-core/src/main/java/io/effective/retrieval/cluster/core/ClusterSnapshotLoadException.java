package io.effective.retrieval.cluster.core;

/** A bounded storage failure; callers need not parse filesystem exception messages. */
public class ClusterSnapshotLoadException extends RuntimeException {
    public enum Operation { LOAD, PUBLISH, CLEANUP, INVALIDATE, HOOK }
    public enum Category { ABSENT_COMPONENT, INCOMPLETE, CORRUPT, INCOMPATIBLE, IO, TRANSIENT_CHANGED, CALLBACK }

    private final Operation operation;
    private final Category category;
    private final boolean committed;
    private final boolean intentVisible;
    private final boolean intentDurable;

    public ClusterSnapshotLoadException(String message) {
        this(message, null);
    }

    public ClusterSnapshotLoadException(String message, Throwable cause) {
        this(Operation.LOAD, Category.IO, message, cause, false, false, false);
    }

    public ClusterSnapshotLoadException(Operation operation, Category category, String message, Throwable cause,
                                        boolean committed, boolean intentVisible, boolean intentDurable) {
        super(message, cause);
        this.operation = java.util.Objects.requireNonNull(operation);
        this.category = java.util.Objects.requireNonNull(category);
        this.committed = committed;
        this.intentVisible = intentVisible;
        this.intentDurable = intentDurable;
    }

    public Operation operation() { return operation; }
    public Category category() { return category; }
    public boolean committed() { return committed; }
    public boolean intentVisible() { return intentVisible; }
    public boolean intentDurable() { return intentDurable; }
}
