package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 063 — FreeMarker structure provider over already-extracted ftl.template
 * fields (042). Pure function of {@link Artifact#fields()}.
 */
class FreeMarkerStructureProviderTest {

    private final FreeMarkerStructureProvider provider = new FreeMarkerStructureProvider();

    @Test
    void surfacesAllSixFieldSectionsWithExactItems() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("formActions", List.of(entry("action", "/save", "method", "POST", "line", 10)));
        fields.put("includes", List.of(entry("path", "/inc/header.ftl", "line", 2)));
        fields.put("macros", List.of(entry("name", "renderRow", "line", 5)));
        fields.put("modelVars", List.of(entry("name", "user", "line", 7)));
        fields.put("securityExpressions", List.of(entry("expression", "hasRole('ADMIN')", "line", 3)));
        fields.put("scriptRefs", List.of(entry("src", "/js/app.js", "line", 1)));
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 50));

        assertThat(sections).extracting(StructureSection::name).containsExactly(
                "formActions", "includes", "macros", "modelVars", "securityExpressions", "scriptRefs");
        assertThat(sections).extracting(StructureSection::title).containsExactly(
                "Form Actions", "Includes", "Macros", "Model Variables", "Security Expressions",
                "Script References");
        assertItem(sections.get(0), "form-action", "/save", "/save", 10);
        assertItem(sections.get(1), "include", "/inc/header.ftl", "/inc/header.ftl", 2);
        assertItem(sections.get(2), "macro", "renderRow", "renderRow", 5);
        assertItem(sections.get(3), "model-var", "user", "user", 7);
        assertItem(sections.get(4), "security-expression", "hasRole('ADMIN')", "hasRole('ADMIN')", 3);
        assertItem(sections.get(5), "script-ref", "/js/app.js", "/js/app.js", 1);
    }

    @Test
    void surfacesFormFieldsSection() {
        // Feature 078: form field names render as a "Form Fields" section.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("formActions", List.of(entry("action", "/save", "line", 1)));
        fields.put("formFields", List.of(entry("name", "orgSid", "line", 2),
                entry("name", "comments", "line", 4)));
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 50));

        StructureSection formFields = sections.stream().filter(s -> s.name().equals("formFields"))
                .findFirst().orElseThrow();
        assertThat(formFields.title()).isEqualTo("Form Fields");
        assertThat(formFields.items()).extracting(StructureSectionItem::kind, StructureSectionItem::label)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("form-field", "orgSid"),
                        org.assertj.core.groups.Tuple.tuple("form-field", "comments"));
    }

    @Test
    void surfacesImportsSectionBetweenIncludesAndMacros() {
        // Feature 073: the new imports field renders as an "Imports" section.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("includes", List.of(entry("path", "/inc/header.ftl", "line", 2)));
        fields.put("imports", List.of(entry("path", "/lib/common.ftl", "line", 1),
                entry("path", "/lib/forms.ftl", "line", 3)));
        fields.put("macros", List.of(entry("name", "renderRow", "line", 5)));
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 50));

        assertThat(sections).extracting(StructureSection::name)
                .containsExactly("includes", "imports", "macros");
        StructureSection imports = sections.get(1);
        assertThat(imports.title()).isEqualTo("Imports");
        assertThat(imports.items()).extracting(StructureSectionItem::kind)
                .containsExactly("import", "import");
        assertThat(imports.items()).extracting(StructureSectionItem::label)
                .containsExactly("/lib/common.ftl", "/lib/forms.ftl");
    }

    @Test
    void emptyFieldsProduceNoSectionsAndNoRawSource() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("formActions", List.of());
        fields.put("includes", List.of());
        fields.put("macros", List.of());
        fields.put("modelVars", List.of());
        fields.put("securityExpressions", List.of());
        fields.put("scriptRefs", List.of());
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 50));

        assertThat(sections).isEmpty();
    }

    @Test
    void listLongerThanCapIsTruncatedToMaxItemsPerSection() {
        List<Map<String, Object>> macros = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            macros.add(entry("name", "macro" + i, "line", i + 1));
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("macros", macros);
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 3));

        assertThat(sections).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("macros");
            assertThat(s.items()).hasSize(3);
            assertThat(s.items()).extracting(StructureSectionItem::label)
                    .containsExactly("macro0", "macro1", "macro2");
        });
    }

    @Test
    void blankOrShapelessEntriesAreSkippedWithoutThrowing() {
        Map<String, Object> fields = new LinkedHashMap<>();
        // A blank primary value and a non-map element must be tolerated.
        fields.put("includes", java.util.Arrays.asList(entry("path", "  ", "line", 1), "  "));
        // A plain-string entry is surfaced by its value.
        fields.put("macros", List.of("standaloneMacro"));
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 50));

        assertThat(sections).extracting(StructureSection::name).containsExactly("macros");
        assertThat(sections.get(0).items()).singleElement()
                .satisfies(it -> assertThat(it.label()).isEqualTo("standaloneMacro"));
    }

    @Test
    void providerIsDiscoverableViaServiceLoaderForFtlTemplate() {
        // FR-006 mechanism: registration makes providersFor("ftl.template") non-empty,
        // so ArtifactStructureService skips the generic-fallback path (058-tested).
        List<StructureProvider> discovered = ServiceLoader.load(StructureProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.supportedKinds().contains("ftl.template"))
                .toList();
        assertThat(discovered).anySatisfy(p -> {
            assertThat(p).isInstanceOf(FreeMarkerStructureProvider.class);
            assertThat(p.pluginId()).isEqualTo("freemarker");
        });
    }

    @Test
    void blankEntriesBeforeCapDoNotConsumeCapSlots() {
        // The cap check precedes the blank-skip continue, so blank entries must not
        // consume a slot: cap=2 over [blank, valid, valid, blank, valid] ⇒ 2 valid items.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("macros", List.of(
                entry("name", "  ", "line", 1), entry("name", "m1", "line", 2),
                entry("name", "m2", "line", 3), entry("name", "  ", "line", 4),
                entry("name", "m3", "line", 5)));
        Artifact artifact = ftl(fields);

        List<StructureSection> sections = provider.sections(artifact, new StructureContext(artifact, 2));

        assertThat(sections).singleElement().satisfies(s ->
                assertThat(s.items()).extracting(StructureSectionItem::label).containsExactly("m1", "m2"));
    }

    private static void assertItem(StructureSection section, String kind, String label, String value, Integer line) {
        assertThat(section.items()).singleElement().satisfies(it -> {
            assertThat(it.kind()).isEqualTo(kind);
            assertThat(it.label()).isEqualTo(label);
            assertThat(it.value()).isEqualTo(value);
            assertThat(it.line()).isEqualTo(line);
        });
    }

    private static Map<String, Object> entry(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static Artifact ftl(Map<String, Object> fields) {
        return new Artifact("ftl.template:WEB-INF/ftl/detail.ftl", "ftl.template", "web", "detail.ftl",
                "WEB-INF/ftl/detail.ftl", "FTL template detail.ftl", "detail",
                "WEB-INF/ftl/detail.ftl", fields, "freemarker", "artifacts-1",
                List.of(new Evidence("freemarker", "WEB-INF/ftl/detail.ftl", 1, 1, "", "test", Confidence.EXACT)));
    }
}
