package io.effective.retrieval.core.api.model.review;

import java.util.Objects;

/**
 * Feature 212 (RC1a): a caller-supplied reference to review, plus how to interpret it.
 *
 * @param ref  the reference value (artifact ID, source path, or symbol name)
 * @param kind how {@code ref} is interpreted
 */
public record ReviewTarget(String ref, TargetKind kind) {
    public ReviewTarget {
        ref = ref == null ? "" : ref.trim();
        kind = Objects.requireNonNull(kind, "kind");
    }
}
