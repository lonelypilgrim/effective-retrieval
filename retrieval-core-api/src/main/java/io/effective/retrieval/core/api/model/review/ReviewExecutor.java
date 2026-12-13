package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 216 (RC3): the SPI for an optional, off-by-default LLM review executor. Discovered via
 * {@code ServiceLoader}; {@code retrieval-core-runtime} defaults to a Noop binding so default builds link no
 * executor (and no network client).
 *
 * <p>The executor is a PURE function of core-api types: it RECEIVES the finished, bounded {@link ReviewPacket}
 * (the graph data, already extracted + ID-stamped) plus caller {@code fragments} and {@link ReviewExecutorConfig},
 * and RETURNS an {@link AdvisoryZone}. It never reaches for graph data and CANNOT mutate the deterministic zone
 * (it does not receive a mutable handle). The returned comments are NOT yet grounding-stamped — the runtime's
 * cited-ID verifier validates and stamps them, and applies the policy.
 *
 * <p>Implementations MUST be local-first and side-effect-free beyond the configured local endpoint, and MUST
 * NOT throw for a recoverable failure where returning {@code null} (degrade to packet-only) is correct; the
 * runtime treats both {@code null} and a thrown exception as "degrade".
 */
public interface ReviewExecutor {

    /** Stable identifier for ordering/diagnostics (e.g. {@code "openai-compatible"}). */
    String id();

    /**
     * Run the role-tuned reviewer over the packet. Returns the advisory zone (comments un-stamped), or
     * {@code null} to degrade to packet-only.
     */
    AdvisoryZone execute(ReviewPacket packet, List<ReviewFragment> fragments, ReviewExecutorConfig config);
}
