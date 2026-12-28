package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 109 (US2) — domain-aware {@link StructureProvider} for {@code test.junit.method}
 * artifacts. Emits a single fixed-order {@code identity} section from the artifact's OWN fields:
 * {@code method} (the artifact name), {@code qualifiedName} ({@code class#method}), {@code testClass}
 * (the {@code testClass} field, omitted when absent/blank), and the declaration {@code line} (from
 * the artifact's first {@code Evidence}, omitted when no evidence). NO {@code annotations} item
 * (annotations are not stored today — descoped). Pure function of own fields/evidence — no graph
 * access, no I/O; never emits raw source or a full method body.
 */
public final class JUnitMethodStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "tests-junit";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("test.junit.method");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        int cap = ctx.maxItemsPerSection();
        List<StructureSectionItem> identity = new ArrayList<>();
        addFact(identity, cap, "method", artifact.name());
        addFact(identity, cap, "qualifiedName", artifact.qualifiedName());
        addFact(identity, cap, "testClass", str(fields, "testClass"));
        addFact(identity, cap, "declaringType", str(fields, "declaringType"));
        addLine(identity, cap, declarationLine(artifact));

        if (identity.isEmpty()) {
            return List.of();
        }
        return List.of(StructureSection.of("identity", "Identity", identity));
    }

    private static Integer declarationLine(Artifact artifact) {
        for (Evidence evidence : artifact.evidence()) {
            if (evidence.lineStart() != null) {
                return evidence.lineStart();
            }
        }
        return null;
    }

    private static void addFact(List<StructureSectionItem> items, int cap, String label, String value) {
        if (items.size() >= cap || value == null || value.isBlank()) {
            return;
        }
        items.add(StructureSectionItem.of(label, "fact", value));
    }

    private static void addLine(List<StructureSectionItem> items, int cap, Integer line) {
        if (items.size() >= cap || line == null) {
            return;
        }
        items.add(StructureSectionItem.of("line", "fact", null, line));
    }

    private static String str(Map<String, Object> fields, String key) {
        Object value = fields.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
