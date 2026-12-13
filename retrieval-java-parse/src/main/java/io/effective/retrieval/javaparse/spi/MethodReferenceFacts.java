package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 245 (Phase 3a, FR-005): one decoded method-reference target from a caller's bytecode, returned by
 * {@link JavaSemanticEnricher#methodReferencesFrom}. A method reference (e.g. {@code Foo::bar},
 * {@code this::baz}) compiles to an {@code invokedynamic} whose {@code LambdaMetafactory} bootstrap carries an
 * {@code implMethod} handle naming the referenced method EXACTLY — so this is a single unambiguous compiler-
 * resolved target, unlike the {@link CalleeSignature} regular-invoke case (which needs a follow-up bucket
 * disambiguation). The plugin resolves {@code (declaringOwnerFqn, name, arity, descriptor)} to a project method
 * artifact directly. Neutral SPI type — never exposes JavaParser/ASM internals.
 *
 * <p>{@code arity} is the IMPL-descriptor argument count (NOT the SAM arity, which differs by one for unbound-
 * instance references like {@code String::length}); {@code descriptor} is the impl method's JVM descriptor.
 */
public record MethodReferenceFacts(String name, int arity, String declaringOwnerFqn, String descriptor) {
    public MethodReferenceFacts {
        name = Objects.requireNonNull(name, "name");
        declaringOwnerFqn = Objects.requireNonNull(declaringOwnerFqn, "declaringOwnerFqn");
        descriptor = Objects.requireNonNull(descriptor, "descriptor");
    }
}
