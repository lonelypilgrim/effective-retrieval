package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 115 — own-fields packet for {@code java.method} / {@code java.constructor}. The provider is a
 * pure function of {@link Artifact#fields()} + the first {@link Evidence} range; it emits NO raw body.
 */
class JavaMemberStructureProviderTest {

    private final JavaMemberStructureProvider provider = new JavaMemberStructureProvider();

    // --- TQ-001: full packet, exact sections + order + values ---

    @Test
    void fullMethodPacketHasExactSectionsAndFacts() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Repo");
        fields.put(JavaArtifactFields.VISIBILITY, "public");
        fields.put(JavaArtifactFields.TEST_SCOPE, "main");
        fields.put(JavaArtifactFields.RETURN_TYPE, "T");
        fields.put(JavaArtifactFields.MODIFIERS, List.of("public", "static"));
        fields.put(JavaArtifactFields.ANNOTATIONS, List.of("Transactional", "Override"));
        fields.put(JavaArtifactFields.THROWS_TYPES, List.of("java.io.IOException", "SQLException"));
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, List.of(typeParam("T"), typeParam("R")));
        fields.put(JavaArtifactFields.PARAMETERS, List.of(
                param("id", "long", false),
                param("entity", "Entity", false)));

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.Repo#save(long,Entity)",
                        "com.acme.Repo#save(long,Entity)", fields, 12, 18),
                ctx());

        assertThat(sections).extracting(StructureSection::name)
                .containsExactly("declaration", "parameters", "modifiers", "annotations", "throws",
                        "typeParameters");

        Map<String, StructureSection> byName = byName(sections);
        Map<String, String> declaration = facts(byName.get("declaration"));
        assertThat(declaration).containsEntry("containingType", "com.acme.Repo")
                .containsEntry("visibility", "public")
                .containsEntry("returnType", "T")
                .containsEntry("signature", "com.acme.Repo#save(long,Entity)")
                .containsEntry("testScope", "main")
                .containsEntry("lineStart", "12")
                .containsEntry("lineEnd", "18");

        assertThat(byName.get("parameters").items())
                .extracting(StructureSectionItem::label, StructureSectionItem::value,
                        StructureSectionItem::kind)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("id", "long", "parameter"),
                        org.assertj.core.groups.Tuple.tuple("entity", "Entity", "parameter"));

        assertThat(byName.get("modifiers").items()).extracting(StructureSectionItem::label)
                .containsExactly("public", "static");
        assertThat(byName.get("modifiers").items()).allSatisfy(i ->
                assertThat(i.kind()).isEqualTo("modifier"));
        assertThat(byName.get("annotations").items()).extracting(StructureSectionItem::label)
                .containsExactly("Transactional", "Override");
        assertThat(byName.get("throws").items()).extracting(StructureSectionItem::label)
                .containsExactly("java.io.IOException", "SQLException");
        assertThat(byName.get("typeParameters").items()).extracting(StructureSectionItem::label)
                .containsExactly("T", "R");
    }

    // --- TQ-002: empty sections are not fabricated ---

    @Test
    void noArgVoidMethodEmitsOnlyDeclarationWithVoidReturn() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Runner");
        fields.put(JavaArtifactFields.VISIBILITY, "public");
        fields.put(JavaArtifactFields.RETURN_TYPE, "void");
        fields.put(JavaArtifactFields.MODIFIERS, List.of());
        fields.put(JavaArtifactFields.ANNOTATIONS, List.of());
        fields.put(JavaArtifactFields.THROWS_TYPES, List.of());
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, List.of());
        fields.put(JavaArtifactFields.PARAMETERS, List.of());

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.Runner#run()", "com.acme.Runner#run()", fields, 5, 7),
                ctx());

        assertThat(sections).extracting(StructureSection::name).containsExactly("declaration");
        assertThat(facts(byName(sections).get("declaration"))).containsEntry("returnType", "void");
        assertThat(byName(sections)).doesNotContainKeys("parameters", "modifiers", "annotations",
                "throws", "typeParameters");
    }

    @Test
    void genericMethodSurfacesTypeParameters() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.RETURN_TYPE, "T");
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, List.of(typeParam("T")));
        fields.put(JavaArtifactFields.PARAMETERS, List.of(param("xs", "List<T>", false)));

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.U#pick(List)", "com.acme.U#pick(List)", fields, 1, 1),
                ctx());

        assertThat(byName(sections).get("typeParameters").items())
                .extracting(StructureSectionItem::label).containsExactly("T");
    }

    // --- TQ-003: constructor ---

    @Test
    void constructorPacketHasNoReturnTypeAndInitSignature() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Repo");
        fields.put(JavaArtifactFields.VISIBILITY, "public");
        fields.put(JavaArtifactFields.PARAMETERS, List.of(param("ds", "DataSource", false)));
        fields.put(JavaArtifactFields.THROWS_TYPES, List.of("SQLException"));
        // No RETURN_TYPE for a constructor.

        Artifact ctor = new Artifact("java.constructor:com.acme.Repo#<init>(DataSource)",
                "java.constructor", "mod", "Repo", "com.acme.Repo#<init>(DataSource)", "summary", "",
                "src/Repo.java", fields, "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/Repo.java", 9, 11, "snip", "decl",
                        Confidence.EXACT)));

        List<StructureSection> sections = provider.sections(ctor, ctx());

        Map<String, String> declaration = facts(byName(sections).get("declaration"));
        assertThat(declaration).doesNotContainKey("returnType");
        assertThat(declaration).containsEntry("signature", "com.acme.Repo#<init>(DataSource)");
        assertThat(byName(sections).get("throws").items()).extracting(StructureSectionItem::label)
                .containsExactly("SQLException");
    }

    @Test
    void supportsMethodAndConstructorKinds() {
        assertThat(provider.supportedKinds()).containsExactlyInAnyOrder("java.method", "java.constructor");
        assertThat(provider.pluginId()).isEqualTo("java-source");
    }

    // --- TQ-004: truncation, no raw source, reduced precision, varargs ---

    @Test
    void providerDoesNotPreTruncateSoCoreCanEmitTruncationMetadata() {
        // Feature 114 pattern: the provider emits ALL items; the core enforceSectionLimits applies the
        // cap and emits the bounded-response truncation + follow-up. Pre-capping would suppress that.
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.RETURN_TYPE, "void");
        List<Map<String, Object>> params = new ArrayList<>();
        List<String> annotations = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            params.add(param("p" + i, "String", false));
            annotations.add("Ann" + i);
        }
        fields.put(JavaArtifactFields.PARAMETERS, params);
        fields.put(JavaArtifactFields.ANNOTATIONS, annotations);

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.M#m()", "com.acme.M#m()", fields, 1, 1),
                new StructureContext(null, 3));

        assertThat(byName(sections).get("parameters").items()).hasSize(10);
        assertThat(byName(sections).get("annotations").items()).hasSize(10);
    }

    @Test
    void neverSurfacesRawSourceBody() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.RETURN_TYPE, "int");
        fields.put(JavaArtifactFields.PARAMETERS, List.of(param("x", "int", false)));

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.M#f(int)", "com.acme.M#f(int)", fields, 1, 3), ctx());

        assertThat(sections).allSatisfy(section -> section.items().forEach(item -> {
            assertThat(JavaArtifactFields.isForbiddenRawSourceField(item.label())).isFalse();
            assertThat(item.kind()).isNotIn("body", "snippet", "source", "rawSource", "bodyPreview");
            if (item.value() != null) {
                assertThat(item.value()).doesNotContain("{").doesNotContain("return ");
            }
        }));
    }

    @Test
    void reducedPrecisionEvidenceOmitsLineFacts() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.RETURN_TYPE, "void");

        Artifact m = new Artifact("java.method:com.acme.M#m()", "java.method", "mod", "m",
                "com.acme.M#m()", "summary", "", "src/M.java", fields, "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/M.java", null, null, "snip", "decl",
                        Confidence.HEURISTIC)));

        Map<String, String> declaration = facts(byName(provider.sections(m, ctx())).get("declaration"));
        assertThat(declaration).doesNotContainKeys("lineStart", "lineEnd");
        assertThat(declaration).containsEntry("returnType", "void");
    }

    @Test
    void varargsParameterRendersEllipsis() {
        Map<String, Object> fields = baseMethodFields();
        fields.put(JavaArtifactFields.RETURN_TYPE, "void");
        fields.put(JavaArtifactFields.PARAMETERS, List.of(param("args", "String", true)));

        List<StructureSection> sections = provider.sections(
                method("java.method:com.acme.M#m(String...)", "com.acme.M#m(String...)", fields, 1, 1),
                ctx());

        assertThat(byName(sections).get("parameters").items())
                .extracting(StructureSectionItem::label, StructureSectionItem::value)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("args", "String..."));
    }

    @Test
    void emptyArtifactWithNoFieldsAndBlankSignatureYieldsNoSections() {
        // Blank qualifiedName + empty fields + reduced-precision evidence (null lines) → nothing to surface.
        Artifact m = new Artifact("java.method:com.acme.M#m()", "java.method", "mod", "m",
                "", "summary", "", "src/M.java", new LinkedHashMap<>(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/M.java", null, null, "snip", "decl",
                        Confidence.HEURISTIC)));
        assertThat(provider.sections(m, ctx())).isEmpty();
    }

    // --- helpers ---

    private static StructureContext ctx() {
        return new StructureContext(null, 50);
    }

    private static Map<String, Object> baseMethodFields() {
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> param(String name, String type, boolean varargs) {
        return Map.of("name", name, "type", type, "modifiers", List.of(), "annotations", List.of(),
                "varargs", varargs);
    }

    private static Map<String, Object> typeParam(String name) {
        return Map.of("name", name, "bounds", List.of());
    }

    private static Artifact method(String id, String qualified, Map<String, Object> fields,
            Integer lineStart, Integer lineEnd) {
        return new Artifact(id, "java.method", "mod", "m", qualified, "summary", "", "src/M.java",
                fields, "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/M.java", lineStart, lineEnd, "snip", "decl",
                        Confidence.EXACT)));
    }

    private static Map<String, StructureSection> byName(List<StructureSection> sections) {
        return sections.stream().collect(Collectors.toMap(StructureSection::name, s -> s));
    }

    private static Map<String, String> facts(StructureSection section) {
        return section.items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
    }
}
