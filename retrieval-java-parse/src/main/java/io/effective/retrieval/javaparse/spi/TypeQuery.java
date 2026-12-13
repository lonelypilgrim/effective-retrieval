package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 241 (contracts/enricher-spi.md): an identity-keyed request for type facts, keyed by the
 * fully-qualified type name. Neutral (no JavaParser AST) so additional resolvers can plug in.
 */
public record TypeQuery(String fqn) {
    public TypeQuery {
        fqn = Objects.requireNonNull(fqn, "fqn");
    }
}
