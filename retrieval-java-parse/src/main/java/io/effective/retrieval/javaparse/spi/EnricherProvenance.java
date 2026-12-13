package io.effective.retrieval.javaparse.spi;

import java.util.Objects;
import java.util.Optional;

/**
 * Feature 241 (FR-007, contracts/enricher-spi.md): where a fact came from, so a consumer can audit and
 * (FR-009) keep source authoritative on disagreement.
 *
 * @param origin                 the producing origin ({@code "bytecode"} | {@code "symbol-solver"}).
 * @param bytecodePath           the {@code .class}/jar a bytecode fact was read from, when applicable.
 * @param sourceNewerThanBytecode true when the source file is newer than the {@code .class} the fact
 *                               came from (FR-008 staleness); always {@code false} for non-bytecode facts.
 * @param note                   an optional provenance note (e.g. {@code "runtime-jdk-only"}).
 */
public record EnricherProvenance(
        String origin,
        Optional<String> bytecodePath,
        boolean sourceNewerThanBytecode,
        Optional<String> note
) {
    public EnricherProvenance {
        origin = Objects.requireNonNull(origin, "origin");
        bytecodePath = bytecodePath == null ? Optional.empty() : bytecodePath;
        note = note == null ? Optional.empty() : note;
    }

    /** A bytecode-origin provenance with the given {@code .class}/jar path + staleness flag. */
    public static EnricherProvenance bytecode(String bytecodePath, boolean sourceNewerThanBytecode) {
        return new EnricherProvenance("bytecode", Optional.ofNullable(bytecodePath), sourceNewerThanBytecode,
                Optional.empty());
    }

    /** A symbol-solver-origin provenance with an optional note (e.g. {@code "runtime-jdk-only"}). */
    public static EnricherProvenance symbolSolver(String note) {
        return new EnricherProvenance("symbol-solver", Optional.empty(), false, Optional.ofNullable(note));
    }
}
