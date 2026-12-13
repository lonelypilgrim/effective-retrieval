package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): the smells section (placeholder). RC1 has no smell detector, so {@code findings}
 * is always empty and {@code detectorAvailable} is false; the assembler also emits a
 * {@code smells.detector_unavailable} diagnostic so empty-because-absent is distinguishable from
 * empty-because-clean (FR-012). The {@code findings} element type is a free-form map for forward
 * compatibility with a future {@code detect_smells} arc.
 *
 * @param findings          smell findings (always empty in RC1)
 * @param detectorAvailable false in RC1
 */
public record SmellsSection(List<java.util.Map<String, Object>> findings, boolean detectorAvailable) {
    public SmellsSection {
        findings = List.copyOf(findings == null ? List.of() : findings);
    }

    /** The RC1 graceful-empty section (no detector). */
    public static SmellsSection unavailable() {
        return new SmellsSection(List.of(), false);
    }
}
