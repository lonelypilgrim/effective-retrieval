package io.effective.retrieval.plugin.js;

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
 * Rich {@link StructureProvider} for {@code js.file} artifacts (Feature 058):
 * a file-facts section with language/size and per-category counts, plus bounded
 * representative items for functions, classes, module imports, AJAX endpoints,
 * jQuery selectors, and data keys. Pure function of {@link Artifact#fields()}.
 */
public final class JavaScriptStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "javascript";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("js.file");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        int cap = ctx.maxItemsPerSection();
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> file = new ArrayList<>();
        addFact(file, "language", str(fields, "language"));
        addFact(file, "sizeBytes", str(fields, "sizeBytes"));
        addCount(file, "functions", list(fields, "functions"));
        addCount(file, "classes", list(fields, "classes"));
        addCount(file, "moduleImports", list(fields, "moduleImports"));
        addCount(file, "ajaxUrls", list(fields, "ajaxUrls"));
        addCount(file, "jquerySelectors", list(fields, "jquerySelectors"));
        addCount(file, "dataKeys", list(fields, "dataKeys"));
        if (!file.isEmpty()) {
            sections.add(StructureSection.of("file", "File", file));
        }

        addMapSection(sections, "functions", "Functions", "function",
                list(fields, "functions"), "name", "kind", cap);
        addMapSection(sections, "classes", "Classes", "class",
                list(fields, "classes"), "name", null, cap);
        addMapSection(sections, "moduleImports", "Module Imports", "import",
                list(fields, "moduleImports"), "specifier", "syntax", cap);
        addMapSection(sections, "ajaxUrls", "AJAX URLs", "endpoint",
                list(fields, "ajaxUrls"), "url", null, cap);
        addMapSection(sections, "jquerySelectors", "jQuery Selectors", "selector",
                list(fields, "jquerySelectors"), "selector", null, cap);
        addMapSection(sections, "dataKeys", "Data Keys", "dataKey",
                list(fields, "dataKeys"), "key", null, cap);

        return sections;
    }

    private static void addMapSection(List<StructureSection> sections, String name, String title, String itemKind,
                                      List<?> values, String labelKey, String valueKey, int cap) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object element : values) {
            if (items.size() >= cap) {
                break;
            }
            if (!(element instanceof Map<?, ?> map)) {
                continue;
            }
            String label = strOf(map.get(labelKey));
            if (label == null) {
                continue;
            }
            String value = valueKey == null ? null : strOf(map.get(valueKey));
            items.add(new StructureSectionItem(label, itemKind, value, intOf(map.get("line")),
                    null, null, null, Map.of()));
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of(name, title, items));
        }
    }

    private static void addCount(List<StructureSectionItem> items, String label, List<?> values) {
        if (!values.isEmpty()) {
            items.add(StructureSectionItem.of(label + "Count", "count", String.valueOf(values.size())));
        }
    }

    private static void addFact(List<StructureSectionItem> items, String label, String value) {
        if (value != null && !value.isBlank()) {
            items.add(StructureSectionItem.of(label, "fact", value));
        }
    }

    private static String str(Map<String, Object> fields, String key) {
        return strOf(fields.get(key));
    }

    private static String strOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer intOf(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private static List<?> list(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof List<?> list ? list : List.of();
    }
}
