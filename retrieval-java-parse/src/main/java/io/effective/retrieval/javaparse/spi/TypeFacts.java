package io.effective.retrieval.javaparse.spi;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Feature 241 (contracts/enricher-spi.md): the type facts an enricher contributes for one FQN — the
 * supertype, implemented interfaces, and declared annotations — each carrying a {@link Confidence}
 * (≤ {@link Confidence#INFERRED}; never {@link Confidence#EXACT}) and {@link EnricherProvenance}.
 *
 * <p>Confidence is validated in the canonical constructor: a fact stronger than {@code INFERRED} is
 * rejected (FR-007). Lists are defensively copied and never null.
 */
public record TypeFacts(
        String fqn,
        Optional<String> superType,
        List<String> interfaces,
        List<String> annotations,
        EnricherProvenance provenance,
        Confidence confidence
) {
    public TypeFacts {
        fqn = Objects.requireNonNull(fqn, "fqn");
        superType = superType == null ? Optional.empty() : superType;
        interfaces = List.copyOf(interfaces == null ? List.of() : interfaces);
        annotations = List.copyOf(annotations == null ? List.of() : annotations);
        provenance = Objects.requireNonNull(provenance, "provenance");
        confidence = Objects.requireNonNull(confidence, "confidence");
        if (confidence == Confidence.EXACT || confidence == Confidence.MANUAL) {
            throw new IllegalArgumentException(
                    "enricher facts must be <= INFERRED confidence (FR-007); got " + confidence);
        }
    }
}
