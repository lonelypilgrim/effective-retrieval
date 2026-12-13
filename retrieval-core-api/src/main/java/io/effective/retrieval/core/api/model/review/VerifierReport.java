package io.effective.retrieval.core.api.model.review;

/**
 * Feature 216 (RC3): the cited-ID verifier's summary over an advisory zone's comments.
 *
 * @param totalComments     comments the executor produced (before any policy drop)
 * @param fullyGrounded     comments whose every cited ID resolved (VERIFIED)
 * @param withUnresolvedIds comments with at least one unresolved cited ID (PARTIAL or UNRESOLVED)
 * @param rejected          comments dropped by the {@code reject} policy (0 under annotate-and-downgrade)
 * @param policy            the applied policy token: {@code annotate-and-downgrade} | {@code reject}
 */
public record VerifierReport(
        int totalComments,
        int fullyGrounded,
        int withUnresolvedIds,
        int rejected,
        String policy) {

    public static final String POLICY_ANNOTATE = "annotate-and-downgrade";
    public static final String POLICY_REJECT = "reject";

    public VerifierReport {
        policy = policy == null || policy.isBlank() ? POLICY_ANNOTATE : policy;
    }
}
