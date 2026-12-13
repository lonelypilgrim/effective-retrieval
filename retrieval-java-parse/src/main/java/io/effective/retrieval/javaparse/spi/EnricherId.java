package io.effective.retrieval.javaparse.spi;

/**
 * Feature 241 (FR-006, contracts/enricher-spi.md): the stable identity of a {@link JavaSemanticEnricher}.
 * Two enrichers ship: {@link #ASM_BYTECODE} (library, in {@code retrieval-java-parse}) and
 * {@link #SYMBOL_SOLVER} (the adapter in {@code retrieval-plugin-java-source}). The id is the value
 * stamped on {@link EnricherProvenance#origin()}-adjacent diagnostics and is stable across runs so
 * downstream consumers can attribute facts deterministically.
 */
public enum EnricherId {
    ASM_BYTECODE("asm-bytecode"),
    SYMBOL_SOLVER("symbol-solver");

    private final String wireName;

    EnricherId(String wireName) {
        this.wireName = wireName;
    }

    /** The stable wire/diagnostic name ({@code "asm-bytecode"} | {@code "symbol-solver"}). */
    public String wireName() {
        return wireName;
    }
}
