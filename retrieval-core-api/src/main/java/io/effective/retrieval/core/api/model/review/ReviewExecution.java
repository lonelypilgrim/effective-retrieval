package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a) + 216 (RC3): the requested execution mode. {@code packet-only} (the default) returns the
 * deterministic packet. {@code advisory} (feature 216) runs the off-by-default local-LLM executor over the
 * packet and appends the non-authoritative advisory zone — but only when an enabled executor is configured;
 * otherwise it degrades to packet-only with an {@code execution.degraded_packet_only} diagnostic (never fails,
 * never reaches a non-local network). {@code backend} is {@code local} (cloud is out of scope);
 * {@code dimensions} are the requested review dimensions; {@code policy} is the cited-ID verifier policy.
 *
 * <p>Feature 240: the default verifier policy is now {@code reject} (was {@code annotate-and-downgrade}) —
 * ungrounded advisory comments are DROPPED by default (deterministic-facts-first), with an
 * {@code execution.ungrounded_rejected} diagnostic reporting the dropped count. {@code annotate-and-downgrade}
 * remains available as an explicit opt-in to keep+flag ungrounded comments. (Behavior change — ledgered,
 * Principle II.)
 *
 * @param mode       {@code packet-only} (default) | {@code advisory}
 * @param backend    {@code local} (default; cloud out of scope)
 * @param dimensions the review dimensions to request (advisory)
 * @param policy     cited-ID verifier policy: {@code reject} (default, feature 240) | {@code annotate-and-downgrade}
 */
public record ReviewExecution(String mode, String backend, List<String> dimensions, String policy) {

    /** The default execution mode. */
    public static final String MODE_PACKET_ONLY = "packet-only";
    /** The advisory mode (runs the executor when one is enabled; else degrades to packet-only). */
    public static final String MODE_ADVISORY = "advisory";

    public ReviewExecution {
        mode = mode == null || mode.isBlank() ? MODE_PACKET_ONLY : mode.trim();
        backend = backend == null || backend.isBlank() ? "local" : backend.trim();
        dimensions = List.copyOf(dimensions == null ? List.of() : dimensions);
        policy = policy == null || policy.isBlank() ? VerifierReport.POLICY_REJECT : policy.trim();
    }

    /** Back-compat 3-arg constructor (default verifier policy = reject, feature 240). */
    public ReviewExecution(String mode, String backend, List<String> dimensions) {
        this(mode, backend, dimensions, VerifierReport.POLICY_REJECT);
    }

    /** The default packet-only execution (policy irrelevant in packet-only; reject for consistency). */
    public static ReviewExecution defaults() {
        return new ReviewExecution(MODE_PACKET_ONLY, "local", List.of(), VerifierReport.POLICY_REJECT);
    }
}
