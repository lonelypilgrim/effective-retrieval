package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 241 (contracts/enricher-spi.md): an identity-keyed request for method facts, keyed by the
 * owner type FQN + method name + JVM/source descriptor. Neutral (no JavaParser AST).
 */
public record CallQuery(String ownerFqn, String methodName, String descriptor) {
    public CallQuery {
        ownerFqn = Objects.requireNonNull(ownerFqn, "ownerFqn");
        methodName = Objects.requireNonNull(methodName, "methodName");
        descriptor = descriptor == null ? "" : descriptor;
    }
}
