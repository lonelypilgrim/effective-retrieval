package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 244 (FR-001/FR-002): one enumerated invoke signature (callee name + arity) from a caller's
 * bytecode, returned by {@link JavaSemanticEnricher#callsFrom}. The single-target / ambiguity / staleness
 * decision is deferred to a follow-up {@link JavaSemanticEnricher#resolveCallSite} lookup so the broad
 * pass reuses the existing single-target gate; this carries only the signature. Neutral SPI type — it
 * never exposes JavaParser/ASM internals.
 */
public record CalleeSignature(String name, int arity) {
    public CalleeSignature {
        name = Objects.requireNonNull(name, "name");
    }
}
