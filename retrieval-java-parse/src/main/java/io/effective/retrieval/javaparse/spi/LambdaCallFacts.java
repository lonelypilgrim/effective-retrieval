package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 246 (Phase 3b, FR-003): one regular invoke observed INSIDE a lambda body, returned by
 * {@link JavaSemanticEnricher#lambdaCallsFrom} for a lexically-enclosing source member. A lambda body
 * compiles to a synthetic {@code lambda$<enclosing>$<n>} method; the invokes it makes
 * ({@code invokevirtual}/{@code invokestatic}/{@code invokeinterface}) each name exactly one
 * compiler-resolved target, so the plugin resolves {@code (declaringOwnerFqn, name, arity, descriptor)}
 * to a project method artifact DIRECTLY via {@code declaringMethod} (no bucket disambiguation, like
 * {@link MethodReferenceFacts}). Neutral SPI type — never exposes JavaParser/ASM internals.
 *
 * <p>{@code arity} is the invoke descriptor's argument count; {@code descriptor} is the invoke's JVM
 * descriptor; {@code declaringOwnerFqn} is the canonical owner FQN (static receiver / declaring class).
 */
public record LambdaCallFacts(String name, int arity, String declaringOwnerFqn, String descriptor) {
    public LambdaCallFacts {
        name = Objects.requireNonNull(name, "name");
        declaringOwnerFqn = Objects.requireNonNull(declaringOwnerFqn, "declaringOwnerFqn");
        descriptor = Objects.requireNonNull(descriptor, "descriptor");
    }
}
