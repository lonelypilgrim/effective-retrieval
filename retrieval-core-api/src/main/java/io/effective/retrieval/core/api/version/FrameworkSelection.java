package io.effective.retrieval.core.api.version;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 122: a resolved framework-version decision for one scope key — the unit persisted in the
 * store and the manifest. The compact projection ({@code versionBand} / {@code versionConfidence} /
 * {@code frameworkDecisionId}) is stamped onto an artifact's open {@code fields} map; the full
 * record (band, dialect, supportLevel, confidence, conflictState, sorted candidateBands, bounded
 * evidence refs) lives only in the store/manifest (FR-006 bounded responses).
 *
 * <p>Invariants: {@code candidateBands} is stored SORTED and has size &gt;= 2 iff
 * {@code conflictState == CONFLICT}; {@code evidenceRefs} is bounded at {@link #MERGED_EVIDENCE_CAP}
 * (8, the single shared "rows a persisted record keeps" bound); {@code versionBand} is non-blank.
 */
public record FrameworkSelection(
        String frameworkDecisionId,
        String pluginId,
        String frameworkId,
        String axis,
        VersionScope scope,
        String versionBand,
        String dialectId,
        SupportLevel supportLevel,
        Confidence confidence,
        ConflictState conflictState,
        List<String> candidateBands,
        List<VersionEvidence> evidenceRefs
) {
    /** Single shared bound for how many evidence rows a persisted record keeps (mirrors the coordinator). */
    public static final int MERGED_EVIDENCE_CAP = 8;

    public FrameworkSelection {
        if (frameworkDecisionId == null || frameworkDecisionId.isBlank()) {
            throw new IllegalArgumentException("frameworkDecisionId is required");
        }
        if (versionBand == null || versionBand.isBlank()) {
            throw new IllegalArgumentException("versionBand is required");
        }
        if (supportLevel == null) {
            throw new IllegalArgumentException("supportLevel is required");
        }
        if (confidence == null) {
            throw new IllegalArgumentException("confidence is required");
        }
        if (conflictState == null) {
            throw new IllegalArgumentException("conflictState is required");
        }
        List<String> sortedBands = new ArrayList<>(candidateBands == null ? List.of() : candidateBands);
        sortedBands.sort(String::compareTo);
        candidateBands = List.copyOf(sortedBands);
        boolean isConflict = conflictState == ConflictState.CONFLICT;
        if (isConflict && candidateBands.size() < 2) {
            throw new IllegalArgumentException("CONFLICT requires >= 2 candidate bands");
        }
        if (!isConflict && !candidateBands.isEmpty()) {
            throw new IllegalArgumentException("NONE must have empty candidate bands");
        }
        List<VersionEvidence> refs = new ArrayList<>(evidenceRefs == null ? List.of() : evidenceRefs);
        if (refs.size() > MERGED_EVIDENCE_CAP) {
            refs = refs.subList(0, MERGED_EVIDENCE_CAP);
        }
        evidenceRefs = List.copyOf(refs);
    }

    /**
     * The three compact fields stamped onto an artifact (FR-009, RC-001): {@code versionBand},
     * {@code versionConfidence} (= {@code confidence.name()}), and {@code frameworkDecisionId}.
     */
    public Map<String, Object> compactProjection() {
        Map<String, Object> compact = new LinkedHashMap<>();
        compact.put("versionBand", versionBand);
        compact.put("versionConfidence", confidence.name());
        compact.put("frameworkDecisionId", frameworkDecisionId);
        return Map.copyOf(compact);
    }
}
