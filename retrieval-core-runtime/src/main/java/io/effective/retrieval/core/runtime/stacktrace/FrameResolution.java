package io.effective.retrieval.core.runtime.stacktrace;

import java.util.List;

/**
 * Feature 193 — one frame's resolution verdict from the deterministic ladder (FR-019..FR-024).
 *
 * <p><b>Band separation (plan-critique PCQ2):</b> {@code confidence} is the FRAME band of the
 * resolution status; the echoed {@link EvidenceRef#confidence()} is the Evidence's OWN band. They
 * may legitimately differ (a unique-name match is frame-EXACT even over rangeless HEURISTIC
 * evidence) and are never conflated.
 *
 * @param status         {@link #STATUS_EXACT} | {@link #STATUS_AMBIGUOUS_OVERLOAD} |
 *                       {@link #STATUS_CLASS_ONLY} | {@link #STATUS_UNMAPPED}
 * @param confidence     EXACT | HEURISTIC (house bands; never INFERRED/MANUAL here)
 * @param artifactId     single-winner statuses only (exact / class_only)
 * @param qualifiedName  from the resolved artifact
 * @param evidence       echoed VERBATIM from {@code Artifact.evidence()} (path, 1-based inclusive
 *                       range, evidence confidence)
 * @param candidates     {@code ambiguous_overload} only; sorted ascending by artifactId (FR-020)
 * @param unmappedReason {@code unmapped} only; pinned ladder order (FR-022):
 *                       synthetic → jdk → not_indexed → third_party
 */
public record FrameResolution(
        String status,
        String confidence,
        String artifactId,
        String qualifiedName,
        EvidenceRef evidence,
        List<Candidate> candidates,
        String unmappedReason
) {
    public static final String STATUS_EXACT = "exact";
    public static final String STATUS_AMBIGUOUS_OVERLOAD = "ambiguous_overload";
    public static final String STATUS_CLASS_ONLY = "class_only";
    public static final String STATUS_UNMAPPED = "unmapped";

    public static final String CONFIDENCE_EXACT = "EXACT";
    public static final String CONFIDENCE_HEURISTIC = "HEURISTIC";

    public static final String REASON_JDK = "jdk";
    public static final String REASON_THIRD_PARTY = "third_party";
    public static final String REASON_SYNTHETIC = "synthetic";
    public static final String REASON_NOT_INDEXED = "not_indexed";

    /** Echo of one {@code Evidence} entry: producer path + 1-based inclusive range + ITS band. */
    public record EvidenceRef(String path, Integer lineStart, Integer lineEnd, String confidence) {
    }

    /** One ambiguous-overload candidate; lists are pre-sorted ascending by artifactId. */
    public record Candidate(String artifactId, String qualifiedName, EvidenceRef evidence) {
    }
}
