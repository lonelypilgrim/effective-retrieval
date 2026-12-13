package io.effective.retrieval.javaparse.spi;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Objects;

/**
 * Feature 242 (FR-010, D1/D5, contracts/call-resolution.md): the resolved call target an enricher
 * contributes for one {@link CallSiteQuery} — the declaring-type FQN + the resolved JVM descriptor —
 * with {@link Confidence} (≤ {@link Confidence#INFERRED}, mirroring {@link MethodFacts}) and
 * {@link EnricherProvenance}. No {@code calls} edge is {@code EXACT} (D1), so the constructor REJECTS
 * {@code EXACT}/{@code MANUAL}.
 */
public record CallTargetFacts(
        String declaringTypeFqn,
        String descriptor,
        EnricherProvenance provenance,
        Confidence confidence
) {
    public CallTargetFacts {
        declaringTypeFqn = Objects.requireNonNull(declaringTypeFqn, "declaringTypeFqn");
        descriptor = descriptor == null ? "" : descriptor;
        provenance = Objects.requireNonNull(provenance, "provenance");
        confidence = Objects.requireNonNull(confidence, "confidence");
        if (confidence == Confidence.EXACT || confidence == Confidence.MANUAL) {
            throw new IllegalArgumentException(
                    "call-target facts must be <= INFERRED confidence (FR-010/D1); got " + confidence);
        }
    }
}
