package io.effective.retrieval.core.runtime.stacktrace;

import java.util.List;

/**
 * Feature 193 — the deterministic "where to start" verdict (FR-025..FR-028).
 *
 * @param status        {@link #STATUS_RESOLVED} (EXACT or class_only winner) |
 *                      {@link #STATUS_AMBIGUOUS} (ambiguous_overload winner — candidates, NO
 *                      suggested call) | {@link #STATUS_NO_PROJECT_FRAME}
 * @param frameIndex    winning frame (single- or ambiguous-winner statuses)
 * @param sectionIndex  the winning frame's section
 * @param artifactId    single-winner only
 * @param qualifiedName single-winner only
 * @param evidence      single-winner only (echoed verbatim)
 * @param confidence    the winning frame's band (EXACT | HEURISTIC)
 * @param candidates    ambiguous winner only (ids + evidence, deterministically ordered)
 * @param reason        deterministic human-readable selection rationale
 * @param suggestedCall single-winner only — schema-valid {@code assemble_fix_context} hint (FR-026)
 */
public record Recommendation(
        String status,
        Integer frameIndex,
        Integer sectionIndex,
        String artifactId,
        String qualifiedName,
        FrameResolution.EvidenceRef evidence,
        String confidence,
        List<FrameResolution.Candidate> candidates,
        String reason,
        SuggestedCall suggestedCall
) {
    public static final String STATUS_RESOLVED = "resolved";
    public static final String STATUS_AMBIGUOUS = "ambiguous";
    public static final String STATUS_NO_PROJECT_FRAME = "no_project_frame_resolved";

    /** A schema-valid follow-up call hint (house 109/180 conventions). */
    public record SuggestedCall(String tool, String artifactId) {
    }
}
