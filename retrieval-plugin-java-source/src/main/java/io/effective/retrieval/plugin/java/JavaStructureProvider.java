package io.effective.retrieval.plugin.java;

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
 * Rich {@link StructureProvider} for Java type declarations (Feature 058).
 * Surfaces the type artifact's own declaration facts only — members
 * ({@code java.method}/{@code java.field}) are separate artifacts and are
 * deferred (research R6). Pure function of {@link Artifact#fields()}; emits no
 * raw source.
 */
public final class JavaStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "java-source";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("java.class", "java.interface", "java.enum", "java.record", "java.annotation");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        int cap = ctx.maxItemsPerSection();
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> declaration = new ArrayList<>();
        addFact(declaration, "declarationKind", str(fields, JavaArtifactFields.DECLARATION_KIND));
        addFact(declaration, "packageName", str(fields, JavaArtifactFields.PACKAGE_NAME));
        addFact(declaration, "visibility", str(fields, JavaArtifactFields.VISIBILITY));
        addFact(declaration, "superclass", str(fields, JavaArtifactFields.SUPERCLASS));
        addFact(declaration, "methodCount", str(fields, JavaArtifactFields.METHOD_COUNT)); // Feature 075
        addFact(declaration, "fieldCount", str(fields, JavaArtifactFields.FIELD_COUNT));   // Feature 075
        addFact(declaration, "sourceRoot", str(fields, JavaArtifactFields.SOURCE_ROOT));
        addFact(declaration, "testScope", str(fields, JavaArtifactFields.TEST_SCOPE));
        if (!declaration.isEmpty()) {
            sections.add(StructureSection.of("declaration", "Declaration", declaration));
        }

        addStringSection(sections, "modifiers", "Modifiers", "modifier",
                list(fields, JavaArtifactFields.MODIFIERS), cap);
        addStringSection(sections, "annotations", "Annotations", "annotation",
                list(fields, JavaArtifactFields.ANNOTATIONS), cap);
        addStringSection(sections, "typeParameters", "Type Parameters", "typeParameter",
                list(fields, JavaArtifactFields.TYPE_PARAMETERS), cap);
        addStringSection(sections, "interfaces", "Interfaces", "interface",
                list(fields, JavaArtifactFields.INTERFACES), cap);
        addImportsSection(sections, list(fields, JavaArtifactFields.IMPORTS), cap);

        return sections;
    }

    private static void addImportsSection(List<StructureSection> sections, List<?> imports, int cap) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object element : imports) {
            if (items.size() >= cap) {
                break;
            }
            if (!(element instanceof Map<?, ?> map)) {
                continue;
            }
            String name = strOf(map.get("name"));
            if (name == null) {
                continue;
            }
            items.add(StructureSectionItem.of(name, "import", strOf(map.get("type"))));
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of("imports", "Imports", items));
        }
    }

    private static void addStringSection(List<StructureSection> sections, String name, String title,
                                         String itemKind, List<?> values, int cap) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object value : values) {
            if (items.size() >= cap) {
                break;
            }
            String label = strOf(value);
            if (label != null) {
                items.add(StructureSectionItem.of(label, itemKind, null));
            }
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of(name, title, items));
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

    private static List<?> list(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof List<?> list ? list : List.of();
    }
}
