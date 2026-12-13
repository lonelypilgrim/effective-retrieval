package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 216 (RC3): one non-authoritative LLM-advisory comment. Severity is ATTENTION-ORDERING, not a
 * verdict (severity is empirically uncorrelated with real faults). Every comment must cite ER artifact IDs;
 * the cited-ID verifier stamps {@link #grounding()} after validating them against the graph.
 *
 * @param dimension     the review dimension (e.g. correctness, maintainability)
 * @param severity      attention-ordering label (e.g. info, warning) — NOT a fault verdict
 * @param message       the advisory prose
 * @param citedIds      the ER artifact IDs the comment cites
 * @param grounding     the verifier's stamp (set after validation; defaults UNRESOLVED)
 * @param unresolvedIds the subset of citedIds that did not resolve (evidence; empty when VERIFIED)
 */
public record AdvisoryComment(
        String dimension,
        String severity,
        String message,
        List<String> citedIds,
        GroundingStatus grounding,
        List<String> unresolvedIds) {

    public AdvisoryComment {
        dimension = dimension == null ? "" : dimension;
        severity = severity == null ? "" : severity;
        message = message == null ? "" : message;
        citedIds = List.copyOf(citedIds == null ? List.of() : citedIds);
        grounding = grounding == null ? GroundingStatus.UNRESOLVED : grounding;
        unresolvedIds = List.copyOf(unresolvedIds == null ? List.of() : unresolvedIds);
    }

    /** A comment as produced by an executor (pre-verification): no grounding stamp yet. */
    public AdvisoryComment(String dimension, String severity, String message, List<String> citedIds) {
        this(dimension, severity, message, citedIds, GroundingStatus.UNRESOLVED, List.of());
    }
}
