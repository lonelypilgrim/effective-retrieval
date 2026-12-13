package io.effective.retrieval.core.api.model.review;

/**
 * Feature 215 (RC2b): the deterministic verdict of a {@link ClaimCheck}. {@code UNVERIFIABLE} is an honest
 * "the graph cannot represent this claim" — never a false confirm/refute.
 */
public enum ClaimVerdict {
    CONFIRMED,
    REFUTED,
    UNVERIFIABLE
}
