package io.effective.retrieval.plugin.struts;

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
 * Rich {@link StructureProvider} for {@code struts.action} artifacts (Feature
 * 058): the action mapping facts plus its forwards as bounded route items.
 * Pure function of {@link Artifact#fields()}.
 */
public final class StrutsStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "struts-xml";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("struts.action");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> action = new ArrayList<>();
        addFact(action, "path", str(fields, "path"));
        addFact(action, "type", str(fields, "type"));
        addFact(action, "method", str(fields, "method"));
        addFact(action, "input", str(fields, "input"));
        addFact(action, "scope", str(fields, "scope"));
        addFact(action, "name", str(fields, "name"));
        if (!action.isEmpty()) {
            sections.add(StructureSection.of("action", "Action", action));
        }

        List<StructureSectionItem> forwards = new ArrayList<>();
        int cap = ctx.maxItemsPerSection();
        for (Object element : list(fields, "forwards")) {
            if (forwards.size() >= cap) {
                break;
            }
            if (!(element instanceof Map<?, ?> map)) {
                continue;
            }
            String path = strOf(map.get("path"));
            String name = strOf(map.get("name"));
            String label = name != null ? name : path;
            if (label == null) {
                continue;
            }
            forwards.add(new StructureSectionItem(label, "route", path, intOf(map.get("line")),
                    null, null, null, Map.of()));
        }
        if (!forwards.isEmpty()) {
            sections.add(StructureSection.of("forwards", "Forwards", forwards));
        }

        return sections;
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
