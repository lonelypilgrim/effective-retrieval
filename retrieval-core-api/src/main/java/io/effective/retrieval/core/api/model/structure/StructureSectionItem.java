package io.effective.retrieval.core.api.model.structure;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Map;

/**
 * One fact within a {@link StructureSection}. {@code label} and {@code kind} are
 * required (Feature 058 clarification); all other fields are optional.
 */
public record StructureSectionItem(
        String label,
        String kind,
        String value,
        Integer line,
        String artifactId,
        String targetId,
        Confidence confidence,
        Map<String, Object> details
) {
    public StructureSectionItem {
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("StructureSectionItem.label is required");
        }
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("StructureSectionItem.kind is required");
        }
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    /** Convenience for a simple label/kind/value fact. */
    public static StructureSectionItem of(String label, String kind, String value) {
        return new StructureSectionItem(label, kind, value, null, null, null, null, Map.of());
    }

    public static StructureSectionItem of(String label, String kind, String value, Integer line) {
        return new StructureSectionItem(label, kind, value, line, null, null, null, Map.of());
    }
}
