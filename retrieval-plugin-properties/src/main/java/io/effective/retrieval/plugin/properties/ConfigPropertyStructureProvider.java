package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 114 — domain-aware {@link StructureProvider} for {@code config.property} artifacts,
 * replacing the generic fallback. Pure function of the artifact's OWN fields + {@link Evidence}
 * (SPI contract): no graph access, no I/O, never emits a raw property VALUE (the producer stores
 * only the key — see {@code PropertiesArtifactExtractor}), the encoded artifact id, or
 * {@code searchableText}.
 *
 * <p>Emits two fixed-order sections:
 * <ul>
 *   <li>{@code key} — the property key, plus (only when the index-time dedup recorded
 *       {@code duplicateOccurrenceCount > 1}) an {@code occurrenceCount} fact and a value-free
 *       {@code duplicateNote} diagnostic.</li>
 *   <li>{@code declaringFiles} — one item per merged {@link Evidence}: the project-root-relative
 *       declaring-file path (in the label) with its 1-based line; (path,line) duplicates are
 *       collapsed. The section is NOT pre-truncated to {@link StructureContext#maxItemsPerSection()};
 *       the core {@code enforceSectionLimits} applies the cap and emits the bounded-response
 *       truncation + follow-up, so this provider emits all (already capped at 8 by the index-time
 *       evidence merge).</li>
 * </ul>
 *
 * <p>The incoming/outgoing {@code configures} usages (with confidence + bounding) are surfaced by the
 * core relationships block, not here — the SPI gives no graph access.
 */
public final class ConfigPropertyStructureProvider implements StructureProvider {

    private static final String KIND = "config.property";

    @Override
    public String pluginId() {
        return "properties";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of(KIND);
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> keyItems = keySection(artifact);
        if (!keyItems.isEmpty()) {
            sections.add(StructureSection.of("key", "Key", keyItems));
        }

        List<StructureSectionItem> files = declaringFiles(artifact);
        if (!files.isEmpty()) {
            sections.add(StructureSection.of("declaringFiles", "Declaring Files", files));
        }
        return sections;
    }

    private static List<StructureSectionItem> keySection(Artifact artifact) {
        List<StructureSectionItem> items = new ArrayList<>();
        String key = key(artifact);
        if (key == null) {
            return items;
        }
        items.add(StructureSectionItem.of("key", "fact", key));
        Integer count = duplicateOccurrenceCount(artifact);
        if (count != null) {
            items.add(StructureSectionItem.of("occurrenceCount", "fact", String.valueOf(count)));
            items.add(StructureSectionItem.of("duplicateNote", "diagnostic",
                    "Key declared " + count + " times across declaring files; occurrences merged."));
        }
        return items;
    }

    private static List<StructureSectionItem> declaringFiles(Artifact artifact) {
        List<StructureSectionItem> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Evidence evidence : artifact.evidence()) {
            String path = evidence.sourcePath();
            if (path == null || path.isBlank()) {
                continue;
            }
            Integer line = evidence.lineStart();
            if (!seen.add(path + "\0" + line)) {
                continue; // collapse duplicate (path,line) pairs
            }
            items.add(new StructureSectionItem(path, "declaringFile", null, line, null, null, null, Map.of()));
        }
        return items;
    }

    /** The key from {@code name}, falling back to the {@code key} field; null when both are blank. */
    private static String key(Artifact artifact) {
        String name = artifact.name();
        if (name != null && !name.isBlank()) {
            return name;
        }
        Object field = artifact.fields().get("key");
        if (field instanceof String text && !text.isBlank()) {
            return text;
        }
        return null;
    }

    /**
     * The index-time {@code duplicateOccurrenceCount} ONLY when present and numerically > 1 (the field
     * is written by the dedup pass solely for genuinely duplicated keys); a non-numeric or {@code <= 1}
     * value is treated as absent (defensive — no fabricated duplicate diagnostic).
     */
    private static Integer duplicateOccurrenceCount(Artifact artifact) {
        Object raw = artifact.fields().get("duplicateOccurrenceCount");
        Integer value = null;
        if (raw instanceof Number number) {
            value = number.intValue();
        } else if (raw instanceof String text) {
            try {
                value = Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return value != null && value > 1 ? value : null;
    }
}
