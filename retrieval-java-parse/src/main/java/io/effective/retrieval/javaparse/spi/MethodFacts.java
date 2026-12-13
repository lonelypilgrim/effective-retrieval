package io.effective.retrieval.javaparse.spi;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Objects;

/**
 * Feature 241 (contracts/enricher-spi.md): the method facts an enricher contributes for one
 * {@link CallQuery} — the declaring-type FQN + resolved descriptor — with {@link Confidence}
 * (≤ {@link Confidence#INFERRED}) and {@link EnricherProvenance}.
 */
public record MethodFacts(
        String declaringTypeFqn,
        String descriptor,
        EnricherProvenance provenance,
        Confidence confidence
) {
    public MethodFacts {
        declaringTypeFqn = Objects.requireNonNull(declaringTypeFqn, "declaringTypeFqn");
        descriptor = descriptor == null ? "" : descriptor;
        provenance = Objects.requireNonNull(provenance, "provenance");
        confidence = Objects.requireNonNull(confidence, "confidence");
        if (confidence == Confidence.EXACT || confidence == Confidence.MANUAL) {
            throw new IllegalArgumentException(
                    "enricher facts must be <= INFERRED confidence (FR-007); got " + confidence);
        }
    }
}
