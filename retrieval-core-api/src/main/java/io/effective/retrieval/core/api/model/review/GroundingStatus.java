package io.effective.retrieval.core.api.model.review;

/**
 * Feature 216 (RC3): the cited-ID grounding stamp for an {@link AdvisoryComment}. Deterministically assigned
 * by the cited-ID verifier: all cited IDs resolve to graph artifacts ({@code VERIFIED}), some do
 * ({@code PARTIAL}), or none do ({@code UNRESOLVED} — almost certainly hallucinated).
 */
public enum GroundingStatus {
    VERIFIED,
    PARTIAL,
    UNRESOLVED
}
