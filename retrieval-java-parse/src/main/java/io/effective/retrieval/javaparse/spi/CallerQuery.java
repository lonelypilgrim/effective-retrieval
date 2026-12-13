package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 244 (FR-002): a query identifying ONE caller method for broad bytecode-invoke enumeration. The
 * structured enclosing-member identity captured at extraction time (never reverse-parsed from the opaque
 * {@code sourceId}), mirroring {@link CallSiteQuery}'s caller half.
 *
 * @param callerOwnerFqn the FQN of the type declaring the caller method.
 * @param callerName     the caller method's name ({@code <init>} for constructors).
 * @param callerArity    the caller method's parameter count.
 */
public record CallerQuery(String callerOwnerFqn, String callerName, int callerArity) {
    public CallerQuery {
        callerOwnerFqn = Objects.requireNonNull(callerOwnerFqn, "callerOwnerFqn");
        callerName = Objects.requireNonNull(callerName, "callerName");
    }
}
