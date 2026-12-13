package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 216 (RC3): the non-authoritative LLM-advisory zone (Zone 2), present ONLY when an executor ran.
 * It NEVER mutates the deterministic zone (Zone 1). {@code producedBy} is the reproducibility key
 * ({@code model, backend, params, promptHash, packetHash, deterministic:false}).
 *
 * @param provenance     always {@code "llm-advisory"}
 * @param producedBy     reproducibility key string (model+backend+params+promptHash+packetHash)
 * @param comments       the (verified, possibly policy-filtered) advisory comments — may be empty when the
 *                       executor ran but produced/kept nothing
 * @param verifierReport the cited-ID verifier summary
 * @param disclaimer     the standing non-authoritative disclaimer
 * @param truncated      whether the comment list was bounded
 * @param omittedCount   comments omitted by the bound
 */
public record AdvisoryZone(
        String provenance,
        String producedBy,
        List<AdvisoryComment> comments,
        VerifierReport verifierReport,
        String disclaimer,
        boolean truncated,
        int omittedCount) {

    public static final String PROVENANCE = "llm-advisory";
    public static final String DISCLAIMER =
            "Non-authoritative LLM advisory. Severity orders review attention, not fault probability. "
            + "Every claim is graph-grounded by cited-ID verification; treat as a hint, not a verdict.";

    public AdvisoryZone {
        provenance = provenance == null || provenance.isBlank() ? PROVENANCE : provenance;
        producedBy = producedBy == null ? "" : producedBy;
        comments = List.copyOf(comments == null ? List.of() : comments);
        disclaimer = disclaimer == null || disclaimer.isBlank() ? DISCLAIMER : disclaimer;
    }
}
