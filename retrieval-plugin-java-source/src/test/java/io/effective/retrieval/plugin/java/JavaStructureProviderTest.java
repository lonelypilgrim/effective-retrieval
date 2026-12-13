package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaStructureProviderTest {

    private final JavaStructureProvider provider = new JavaStructureProvider();

    @Test
    void surfacesDeclarationFactsAndNoMembersSection() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.DECLARATION_KIND, "class");
        fields.put(JavaArtifactFields.PACKAGE_NAME, "com.example");
        fields.put(JavaArtifactFields.VISIBILITY, "public");
        fields.put(JavaArtifactFields.SUPERCLASS, "com.example.Base");
        fields.put(JavaArtifactFields.MODIFIERS, List.of("public", "final"));
        fields.put(JavaArtifactFields.ANNOTATIONS, List.of("Service"));
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, List.of("T"));
        fields.put(JavaArtifactFields.INTERFACES, List.of("java.lang.Runnable"));
        fields.put(JavaArtifactFields.IMPORTS, List.of(Map.of("name", "com.foo.Bar", "type", "single")));

        List<StructureSection> sections = provider.sections(
                artifact("java.class:com.example.OrderService", "java.class", fields), ctx());

        Map<String, StructureSection> byName = byName(sections);
        assertThat(byName).containsKeys("declaration", "modifiers", "annotations", "typeParameters",
                "interfaces", "imports");
        assertThat(byName).doesNotContainKeys("members", "methods", "fields");

        Map<String, String> declaration = facts(byName.get("declaration"));
        assertThat(declaration).containsEntry("declarationKind", "class")
                .containsEntry("packageName", "com.example")
                .containsEntry("visibility", "public")
                .containsEntry("superclass", "com.example.Base");

        assertThat(byName.get("modifiers").items()).extracting(StructureSectionItem::label)
                .containsExactly("public", "final");
        assertThat(byName.get("modifiers").items()).allSatisfy(item ->
                assertThat(item.kind()).isEqualTo("modifier"));

        StructureSectionItem anImport = byName.get("imports").items().get(0);
        assertThat(anImport.label()).isEqualTo("com.foo.Bar");
        assertThat(anImport.kind()).isEqualTo("import");
        assertThat(anImport.value()).isEqualTo("single");
    }

    @Test
    void surfacesMemberCountsInDeclarationSection() {
        // Feature 075: methodCount/fieldCount appear as declaration facts (members themselves are
        // navigable via the `declares` graph links, not a provider section).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.DECLARATION_KIND, "class");
        fields.put(JavaArtifactFields.METHOD_COUNT, 7);
        fields.put(JavaArtifactFields.FIELD_COUNT, 3);

        List<StructureSection> sections = provider.sections(
                artifact("java.class:com.example.Repo", "java.class", fields), ctx());

        Map<String, String> declaration = facts(byName(sections).get("declaration"));
        assertThat(declaration).containsEntry("methodCount", "7").containsEntry("fieldCount", "3");
        // Still no members/methods/fields SECTION — members are surfaced via `declares` relationships.
        assertThat(byName(sections)).doesNotContainKeys("members", "methods", "fields");
    }

    @Test
    void supportsAllTypeDeclarationKinds() {
        assertThat(provider.supportedKinds()).contains("java.class", "java.interface", "java.enum",
                "java.record", "java.annotation");
        assertThat(provider.pluginId()).isEqualTo("java-source");
    }

    private static StructureContext ctx() {
        return new StructureContext(null, 50);
    }

    private static Map<String, StructureSection> byName(List<StructureSection> sections) {
        return sections.stream().collect(Collectors.toMap(StructureSection::name, s -> s));
    }

    private static Map<String, String> facts(StructureSection section) {
        return section.items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
    }

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        return new Artifact(id, kind, "mod", "OrderService", id, "summary", "", "src/Main.java", fields,
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/Main.java", 1, 1, "snip", "decl", Confidence.EXACT)));
    }
}
