package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Kind-agnostic fallback used when no {@link io.effective.retrieval.core.api.plugin.StructureProvider}
 * owns an artifact's kind, or when a provider throws (Feature 058, research R2).
 * Surfaces the artifact's own {@code fields()} as a single bounded section,
 * applying a denylist plus a per-value character cap so large/raw content never
 * leaks. Identity/summary/source-location are carried by the envelope's
 * {@code ArtifactIdentity}, so they are not duplicated here.
 */
public final class GenericStructureFallback {

    /** Field keys never surfaced — they carry large/raw content. */
    static final Set<String> DENYLIST = Set.of("searchableText", "methodBody", "content", "source");

    /** Per-value character cap; longer values are summarized, not dropped. */
    static final int VALUE_CAP = 512;

    static final String SECTION_NAME = "fields";

    public List<StructureSection> sections(Artifact artifact) {
        Map<String, Object> fields = new TreeMap<>(artifact.fields());
        List<StructureSectionItem> items = new ArrayList<>();
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            String key = entry.getKey();
            if (DENYLIST.contains(key) || entry.getValue() == null) {
                continue;
            }
            items.add(StructureSectionItem.of(key, "field", render(entry.getValue())));
        }
        if (items.isEmpty()) {
            return List.of();
        }
        return List.of(StructureSection.of(SECTION_NAME, "Fields", items));
    }

    private static String render(Object value) {
        if (value instanceof Collection<?> collection) {
            List<String> parts = new ArrayList<>();
            for (Object element : collection) {
                parts.add(cap(String.valueOf(element)));
            }
            return cap("[" + String.join(", ", parts) + "]");
        }
        return cap(String.valueOf(value));
    }

    private static String cap(String value) {
        if (value.length() > VALUE_CAP) {
            return "<" + value.length() + " chars omitted>";
        }
        return value;
    }
}
