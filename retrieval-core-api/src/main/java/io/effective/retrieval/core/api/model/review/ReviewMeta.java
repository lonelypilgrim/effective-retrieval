package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import java.util.List;
import java.util.Objects;

/**
 * Feature 212 (RC1a): the always-present meta block of a {@link ReviewPacket} (FR-009/FR-022). All of
 * {@code bounds}, {@code truncated}, {@code cursor}, {@code responseConfidence} are part of the required
 * output contract — present even on the {@code NOT_INDEXED} envelope.
 *
 * @param tool               always {@code "assemble_review_context"}
 * @param role               the echoed role token
 * @param generation         generation/freshness identifiers (192 honesty)
 * @param freshness          honest freshness state
 * @param resolvedTargets    targets with {@link Resolution#EXACT}/{@link Resolution#INFERRED}
 * @param unresolvedTargets  targets with {@link Resolution#AMBIGUOUS}/{@link Resolution#UNRESOLVED}
 * @param bounds             the bounds applied
 * @param truncated          true when any section omitted content
 * @param cursor             follow-up cursor; {@code null} when nothing omitted (FR-020)
 * @param responseConfidence overall response confidence
 * @param diagnostics        stable diagnostic codes
 */
public record ReviewMeta(
        String tool,
        String role,
        GenerationInfo generation,
        GenerationFreshnessState freshness,
        List<ResolvedTarget> resolvedTargets,
        List<ResolvedTarget> unresolvedTargets,
        ReviewBounds bounds,
        boolean truncated,
        String cursor,
        Confidence responseConfidence,
        List<ReviewDiagnostic> diagnostics) {

    /** The fixed tool name. */
    public static final String TOOL = "assemble_review_context";

    public ReviewMeta {
        tool = tool == null || tool.isBlank() ? TOOL : tool.trim();
        role = role == null ? "" : role.trim();
        freshness = Objects.requireNonNull(freshness, "freshness");
        resolvedTargets = List.copyOf(resolvedTargets == null ? List.of() : resolvedTargets);
        unresolvedTargets = List.copyOf(unresolvedTargets == null ? List.of() : unresolvedTargets);
        responseConfidence = responseConfidence == null ? Confidence.HEURISTIC : responseConfidence;
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        // cursor is intentionally nullable (null IFF nothing omitted); bounds may be null pre-stamping.
    }
}
