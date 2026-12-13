package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 109 (US2) — exact own-fields section content for {@link JUnitMethodStructureProvider}
 * over CONSTRUCTED {@code test.junit.method} artifacts. Pure function of the artifact's own
 * {@code name}/{@code qualifiedName}/{@code testClass} field/first {@code Evidence} — NO graph
 * access, NO annotations item (descoped: annotations are not stored today).
 */
class JUnitMethodStructureProviderTest {

    private final JUnitMethodStructureProvider provider = new JUnitMethodStructureProvider();

    @Test
    void declaresKindAndPluginId() {
        assertThat(provider.pluginId()).isEqualTo("tests-junit");
        assertThat(provider.supportedKinds()).containsExactly("test.junit.method");
    }

    @Test
    void fullArtifactSurfacesMethodTestClassQualifiedNameAndDeclarationLine() {
        Artifact method = method("shouldCreatePatient", "org.openmrs.api.PatientServiceTest",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), 42);

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 50));

        assertThat(sections).extracting(StructureSection::name).containsExactly("identity");
        StructureSection identity = sections.get(0);
        assertThat(identity.items())
                .extracting(StructureSectionItem::label)
                .containsExactly("method", "qualifiedName", "testClass", "line");
        Map<String, String> values = labelToValue(identity);
        assertThat(values)
                .containsEntry("method", "shouldCreatePatient")
                .containsEntry("qualifiedName", "org.openmrs.api.PatientServiceTest#shouldCreatePatient")
                .containsEntry("testClass", "org.openmrs.api.PatientServiceTest");
        // The declaration line is carried in the typed line slot, as the integer 42.
        StructureSectionItem line = identity.items().get(3);
        assertThat(line.label()).isEqualTo("line");
        assertThat(line.line()).isEqualTo(42);
    }

    @Test
    void absentTestClassIsOmittedWithoutThrowing() {
        Artifact method = method("shouldDoThing", "org.example.FooTest", Map.of(), 10);

        StructureContext ctx = new StructureContext(method, 50);
        assertThatCode(() -> provider.sections(method, ctx)).doesNotThrowAnyException();
        List<StructureSection> sections = provider.sections(method, ctx);

        assertThat(sections.get(0).items())
                .extracting(StructureSectionItem::label)
                .containsExactly("method", "qualifiedName", "line");
        assertThat(labelToValue(sections.get(0)))
                .containsEntry("method", "shouldDoThing")
                .containsEntry("qualifiedName", "org.example.FooTest#shouldDoThing")
                .doesNotContainKey("testClass");
    }

    @Test
    void blankTestClassIsOmitted() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("testClass", "   ");
        Artifact method = method("shouldDoThing", "org.example.FooTest", fields, 10);

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 50));

        assertThat(sections.get(0).items()).extracting(StructureSectionItem::label)
                .doesNotContain("testClass");
    }

    @Test
    void noEvidenceLineOmitsTheLineItem() {
        Artifact method = methodNoLine("shouldDoThing", "org.example.FooTest",
                Map.of("testClass", "org.example.FooTest"));

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 50));

        assertThat(sections.get(0).items())
                .extracting(StructureSectionItem::label)
                .containsExactly("method", "qualifiedName", "testClass");
    }

    @Test
    void neverEmitsAnnotationsItem() {
        Artifact method = method("shouldCreatePatient", "org.openmrs.api.PatientServiceTest",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), 42);

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 50));

        for (StructureSection section : sections) {
            assertThat(section.items()).extracting(StructureSectionItem::label)
                    .doesNotContain("annotations", "@Test");
        }
    }

    @Test
    void sectionsAreByteIdenticalAcrossRuns() {
        Artifact method = method("shouldCreatePatient", "org.openmrs.api.PatientServiceTest",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), 42);

        List<StructureSection> first = provider.sections(method, new StructureContext(method, 50));
        List<StructureSection> second = provider.sections(method, new StructureContext(method, 50));

        assertThat(render(second)).isEqualTo(render(first));
    }

    @Test
    void honorsMaxItemsPerSectionCap() {
        Artifact method = method("shouldCreatePatient", "org.openmrs.api.PatientServiceTest",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), 42);

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 2));

        assertThat(sections.get(0).items()).extracting(StructureSectionItem::label)
                .containsExactly("method", "qualifiedName");
    }

    @Test
    void neverEmitsRawSourceOrMethodBody() {
        Artifact method = method("shouldCreatePatient", "org.openmrs.api.PatientServiceTest",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), 42);

        List<StructureSection> sections = provider.sections(method, new StructureContext(method, 50));

        for (StructureSection section : sections) {
            for (StructureSectionItem item : section.items()) {
                if (item.value() != null) {
                    assertThat(item.value()).doesNotContain("{").doesNotContain("assert");
                }
            }
        }
    }

    private static Map<String, String> labelToValue(StructureSection section) {
        Map<String, String> out = new LinkedHashMap<>();
        for (StructureSectionItem item : section.items()) {
            out.put(item.label(), item.value());
        }
        return out;
    }

    private static String render(List<StructureSection> sections) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : sections) {
            sb.append(section.name()).append('|').append(section.title()).append('\n');
            for (StructureSectionItem item : section.items()) {
                sb.append("  ").append(item.label()).append('=').append(item.value())
                        .append('#').append(item.kind()).append('@').append(item.line()).append('\n');
            }
        }
        return sb.toString();
    }

    private static Artifact method(String name, String fqn, Map<String, Object> fields, int line) {
        String qualifiedName = fqn + "#" + name;
        Evidence evidence = new Evidence("tests-junit", srcPath(fqn), line, line, name, "test method",
                Confidence.EXACT);
        return new Artifact("test.junit.method:" + qualifiedName, "test.junit.method", "root", name, qualifiedName,
                "JUnit test " + qualifiedName, name + " " + qualifiedName, srcPath(fqn), Map.copyOf(fields),
                "tests-junit", "gen-1", List.of(evidence));
    }

    private static Artifact methodNoLine(String name, String fqn, Map<String, Object> fields) {
        String qualifiedName = fqn + "#" + name;
        Evidence evidence = new Evidence("tests-junit", srcPath(fqn), null, null, name, "test method",
                Confidence.EXACT);
        return new Artifact("test.junit.method:" + qualifiedName, "test.junit.method", "root", name, qualifiedName,
                "JUnit test " + qualifiedName, name + " " + qualifiedName, srcPath(fqn), Map.copyOf(fields),
                "tests-junit", "gen-1", List.of(evidence));
    }

    private static String srcPath(String fqn) {
        return "src/test/java/" + fqn.replace('.', '/') + ".java";
    }
}
