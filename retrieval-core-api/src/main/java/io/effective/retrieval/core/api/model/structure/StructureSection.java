package io.effective.retrieval.core.api.model.structure;

import java.util.List;

/**
 * A named, ordered, bounded group of typed items. {@code truncation} is non-null
 * only when this section's items were capped.
 */
public record StructureSection(
        String name,
        String title,
        List<StructureSectionItem> items,
        StructureTruncation truncation
) {
    public StructureSection {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("StructureSection.name is required");
        }
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static StructureSection of(String name, String title, List<StructureSectionItem> items) {
        return new StructureSection(name, title, items, null);
    }
}
