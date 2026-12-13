package io.effective.retrieval.plugin.java;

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
 * Feature 115 — first-class own-fields {@link StructureProvider} for {@code java.method} and
 * {@code java.constructor} artifacts, replacing the generic field-dump fallback. Pure function of the
 * artifact's OWN {@link Artifact#fields()} (written by {@link JavaDeclarationArtifactFactory}) plus the
 * first declaration {@link Evidence} range. Emits NO raw method/constructor body, snippet, or source
 * text (SPI + constitution).
 *
 * <p>Sections, in fixed order: {@code declaration} (containingType, visibility, returnType — methods
 * only —, signature, testScope, lineStart, lineEnd), {@code parameters} (ordered name:type), then
 * {@code modifiers}, {@code annotations}, {@code throws}, {@code typeParameters}. Empty sections are
 * omitted (never fabricated). List sections are NOT pre-truncated here: the core
 * {@code ArtifactStructureService.enforceSectionLimits} applies {@link StructureContext#maxItemsPerSection()}
 * and emits the bounded-response truncation + follow-up metadata (mirrors feature 114's
 * {@code ConfigPropertyStructureProvider}); pre-capping would suppress that signal.
 *
 * <p>Callers/callees of the method are surfaced by the core relationships block (incoming/outgoing
 * {@code calls} links with confidence); test-callers are surfaced by feature 113's
 * {@code get_test_coverage} / {@code test-coverage}. The SPI gives no graph access, so this provider
 * never walks the graph.
 */
public final class JavaMemberStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "java-source";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("java.method", "java.constructor");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        List<StructureSection> sections = new ArrayList<>();

        List<StructureSectionItem> declaration = new ArrayList<>();
        addFact(declaration, "containingType", str(fields, JavaArtifactFields.CONTAINING_TYPE));
        addFact(declaration, "visibility", str(fields, JavaArtifactFields.VISIBILITY));
        addFact(declaration, "returnType", str(fields, JavaArtifactFields.RETURN_TYPE));
        addFact(declaration, "signature", artifact.qualifiedName());
        addFact(declaration, "testScope", str(fields, JavaArtifactFields.TEST_SCOPE));
        Evidence range = firstEvidence(artifact);
        if (range != null) {
            addFact(declaration, "lineStart", boxed(range.lineStart()));
            addFact(declaration, "lineEnd", boxed(range.lineEnd()));
        }
        if (!declaration.isEmpty()) {
            sections.add(StructureSection.of("declaration", "Declaration", declaration));
        }

        addParameters(sections, list(fields, JavaArtifactFields.PARAMETERS));
        addStringSection(sections, "modifiers", "Modifiers", "modifier",
                list(fields, JavaArtifactFields.MODIFIERS));
        addStringSection(sections, "annotations", "Annotations", "annotation",
                list(fields, JavaArtifactFields.ANNOTATIONS));
        addStringSection(sections, "throws", "Throws", "throws",
                list(fields, JavaArtifactFields.THROWS_TYPES));
        addTypeParameters(sections, list(fields, JavaArtifactFields.TYPE_PARAMETERS));

        return sections;
    }

    private static void addParameters(List<StructureSection> sections, List<?> parameters) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object element : parameters) {
            if (!(element instanceof Map<?, ?> map)) {
                continue;
            }
            String name = strOf(map.get("name"));
            String type = strOf(map.get("type"));
            if (name == null) {
                continue;
            }
            if (type != null && Boolean.TRUE.equals(map.get("varargs"))) {
                type = type + "...";
            }
            items.add(StructureSectionItem.of(name, "parameter", type));
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of("parameters", "Parameters", items));
        }
    }

    private static void addTypeParameters(List<StructureSection> sections, List<?> typeParameters) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object element : typeParameters) {
            if (!(element instanceof Map<?, ?> map)) {
                continue;
            }
            String name = strOf(map.get("name"));
            if (name != null) {
                items.add(StructureSectionItem.of(name, "typeParameter", null));
            }
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of("typeParameters", "Type Parameters", items));
        }
    }

    private static void addStringSection(List<StructureSection> sections, String name, String title,
            String itemKind, List<?> values) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (Object value : values) {
            String label = strOf(value);
            if (label != null) {
                items.add(StructureSectionItem.of(label, itemKind, null));
            }
        }
        if (!items.isEmpty()) {
            sections.add(StructureSection.of(name, title, items));
        }
    }

    private static Evidence firstEvidence(Artifact artifact) {
        List<Evidence> evidence = artifact.evidence();
        return evidence == null || evidence.isEmpty() ? null : evidence.get(0);
    }

    private static void addFact(List<StructureSectionItem> items, String label, String value) {
        if (value != null && !value.isBlank()) {
            items.add(StructureSectionItem.of(label, "fact", value));
        }
    }

    private static String boxed(Integer value) {
        return value == null ? null : String.valueOf(value);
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
