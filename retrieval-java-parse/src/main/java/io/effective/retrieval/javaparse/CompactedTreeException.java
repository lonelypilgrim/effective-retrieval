package io.effective.retrieval.javaparse;

/**
 * Feature 486 (FR-004): thrown when code tries to grow one of a cached tree's shared empty lists,
 * for example by adding a child, an orphan comment or an observer to a node of a tree served by the
 * parse cache. Cached trees are read-only (FR-006); such a call is a defect in the caller.
 *
 * <p>It extends {@link UnsupportedOperationException}, which is what JavaParser's callers already
 * expect from a list that refuses growth.
 */
final class CompactedTreeException extends UnsupportedOperationException {

    private static final long serialVersionUID = 1L;

    CompactedTreeException(String operation) {
        super("parse-cache tree is compacted: " + operation + " on a shared empty list");
    }
}
