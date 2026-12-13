package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rich {@link StructureProvider} for {@code ftl.template} artifacts (Feature 063):
 * surfaces the template's form actions, includes, macros, model variables, security
 * expressions, and script references from the fields the FreeMarker extractor (042)
 * already populated. Pure function of {@link Artifact#fields()} — no graph, no I/O,
 * never reads raw template source.
 */
public final class FreeMarkerStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "freemarker";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("ftl.template");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        List<StructureSection> sections = new ArrayList<>();
        addListSection(sections, fields, "formActions", "Form Actions", "form-action", "action", ctx);
        addListSection(sections, fields, "formFields", "Form Fields", "form-field", "name", ctx); // Feature 078
        addListSection(sections, fields, "includes", "Includes", "include", "path", ctx);
        addListSection(sections, fields, "imports", "Imports", "import", "path", ctx); // Feature 073
        addListSection(sections, fields, "macros", "Macros", "macro", "name", ctx);
        addListSection(sections, fields, "modelVars", "Model Variables", "model-var", "name", ctx);
        addListSection(sections, fields, "securityExpressions", "Security Expressions",
                "security-expression", "expression", ctx);
        addListSection(sections, fields, "scriptRefs", "Script References", "script-ref", "src", ctx);
        return sections;
    }

    /**
     * Builds one bounded section from a list field. Each entry is either a compact
     * map carrying the primary key (+ optional {@code line}) or a plain string;
     * blank/unreadable entries are skipped. Capped at {@code maxItemsPerSection()}.
     *
     * <p>Only the primary key is surfaced as the item label/value; secondary keys
     * (e.g. a {@code formActions} entry's {@code method}) are intentionally omitted
     * to keep items compact — the action target is the navigation-relevant value.
     */
    private static void addListSection(List<StructureSection> sections, Map<String, Object> fields,
            String field, String title, String itemKind, String primaryKey, StructureContext ctx) {
        if (!(fields.get(field) instanceof List<?> entries) || entries.isEmpty()) {
            return;
        }
        List<StructureSectionItem> items = new ArrayList<>();
        int cap = ctx.maxItemsPerSection();
        for (Object element : entries) {
            if (items.size() >= cap) {
                break;
            }
            String label;
            Integer line = null;
            if (element instanceof Map<?, ?> map) {
                label = strOf(map.get(primaryKey));
                line = intOf(map.get("line"));
            } else {
                label = strOf(element);
            }
            if (label == null || label.isBlank()) {
                continue;
            }
            items.add(StructureSectionItem.of(label, itemKind, label, line));
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of(field, title, items));
        }
    }

    private static String strOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer intOf(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }
}
