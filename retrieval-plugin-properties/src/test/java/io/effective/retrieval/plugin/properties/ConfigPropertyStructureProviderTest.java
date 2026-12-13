package io.effective.retrieval.plugin.properties;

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
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 114 — unit coverage for {@link ConfigPropertyStructureProvider} as a pure own-field
 * function (TQ-001 golden + determinism, TQ-002 single-occurrence negative, TQ-004 edge/boundary).
 * The provider never reads links (the {@code configures} usages are core-composed and asserted in the
 * retrieval-tests E2E), so these tests assert only its own {@code key} + {@code declaringFiles}
 * sections, and that NO raw value / encoded id / searchableText leaks.
 */
class ConfigPropertyStructureProviderTest {

    private final ConfigPropertyStructureProvider provider = new ConfigPropertyStructureProvider();

    @Test
    void registrationMetadataMatchesSpi() {
        assertThat(provider.pluginId()).isEqualTo("properties");
        assertThat(provider.supportedKinds()).containsExactly("config.property");
    }

    @Test
    void duplicatedKeyEmitsGoldenKeyAndDeclaringFilesSections() {
        Artifact artifact = property("error.title", 19, List.of(
                ev("src/main/resources/messages.properties", 4),
                ev("src/main/resources/messages_fr.properties", 9),
                ev("src/main/resources/messages_es.properties", 12)));

        List<StructureSection> sections = provider.sections(artifact, ctx(20));

        assertThat(sections).extracting(StructureSection::name).containsExactly("key", "declaringFiles");
        assertThat(sections).extracting(StructureSection::title).containsExactly("Key", "Declaring Files");

        // key section: exactly key + occurrenceCount + duplicateNote, in fixed order.
        assertThat(render(sections.get(0))).containsExactly(
                "key=error.title#fact@null",
                "occurrenceCount=19#fact@null",
                "duplicateNote=Key declared 19 times across declaring files; occurrences merged."
                        + "#diagnostic@null");

        // declaringFiles: one item per evidence, label=path, kind=declaringFile, line=lineStart.
        assertThat(render(sections.get(1))).containsExactly(
                "src/main/resources/messages.properties=null#declaringFile@4",
                "src/main/resources/messages_fr.properties=null#declaringFile@9",
                "src/main/resources/messages_es.properties=null#declaringFile@12");

        // No raw value / encoded id / searchableText leak: every value is either the key, the count,
        // the fixed note, or null (declaring-file items carry the path in the LABEL, value=null).
        for (StructureSection section : sections) {
            for (StructureSectionItem item : section.items()) {
                assertThat(String.valueOf(item.value())).doesNotContain("config.property:");
            }
        }
    }

    @Test
    void outputIsDeterministicAcrossRepeatedCalls() {
        Artifact artifact = property("a.b", 3, List.of(ev("m.properties", 1), ev("m_de.properties", 2)));
        assertThat(flatten(provider.sections(artifact, ctx(20))))
                .isEqualTo(flatten(provider.sections(artifact, ctx(20))));
    }

    @Test
    void singleOccurrenceKeyHasNoOccurrenceCountOrDuplicateNote() {
        Artifact artifact = property("app.timeout", null, List.of(ev("src/main/resources/app.properties", 7)));

        List<StructureSection> sections = provider.sections(artifact, ctx(20));

        assertThat(render(sections.get(0))).containsExactly("key=app.timeout#fact@null");
        assertThat(render(sections.get(0))).noneMatch(s -> s.startsWith("occurrenceCount"));
        assertThat(render(sections.get(0))).noneMatch(s -> s.startsWith("duplicateNote"));
        assertThat(render(sections.get(1))).containsExactly(
                "src/main/resources/app.properties=null#declaringFile@7");
    }

    @Test
    void nonNumericOrNonPositiveDuplicateCountIsTreatedAsAbsent() {
        Artifact textCount = property("k1", null, List.of(ev("a.properties", 1)));
        Map<String, Object> f1 = new LinkedHashMap<>(textCount.fields());
        f1.put("duplicateOccurrenceCount", "lots");
        Artifact malformed = withFields(textCount, f1);
        assertThat(render(provider.sections(malformed, ctx(20)).get(0))).containsExactly("key=k1#fact@null");

        Artifact one = property("k2", 1, List.of(ev("a.properties", 1)));
        assertThat(render(provider.sections(one, ctx(20)).get(0))).containsExactly("key=k2#fact@null");
    }

    @Test
    void evidenceWithNullLineOmitsLineAndDuplicatePathLinePairsAreDeduplicated() {
        Artifact artifact = property("k", 2, new ArrayList<>(List.of(
                ev("a.properties", null),
                ev("a.properties", null),     // duplicate (path,line) — dropped
                ev("a.properties", 5))));      // same path, different line — kept

        List<String> files = render(provider.sections(artifact, ctx(20)).get(1));
        assertThat(files).containsExactly(
                "a.properties=null#declaringFile@null",
                "a.properties=null#declaringFile@5");
    }

    @Test
    void doesNotPreTruncateDeclaringFilesEvenWhenCapIsSmaller() {
        // The provider must emit ALL declaring files so core enforceSectionLimits can truncate and
        // emit the bounded-response metadata (FR-003). A small ctx cap must NOT shrink the section.
        Artifact artifact = property("k", 4, List.of(
                ev("a.properties", 1), ev("b.properties", 2), ev("c.properties", 3)));
        List<StructureSection> sections = provider.sections(artifact, ctx(1));
        assertThat(sections.get(1).items()).hasSize(3);
    }

    @Test
    void keyResolvesFromNameAndAllEvidenceBecomesDeclaringFiles() {
        // A real config.property always has a non-blank name + at least one evidence (model
        // invariants), so the provider always emits both sections; here the "key" FIELD is absent
        // and the key resolves from artifact.name() (FR-002 fallback target).
        Artifact noKeyField = new Artifact("config.property:lonely", "config.property", "root", "lonely",
                "lonely", "Configuration property lonely", "lonely", "x.properties",
                Map.of(), "properties", "artifacts-1", List.of(ev("x.properties", 3)));
        List<StructureSection> sections = provider.sections(noKeyField, ctx(20));
        assertThat(sections).extracting(StructureSection::name).containsExactly("key", "declaringFiles");
        assertThat(render(sections.get(0))).containsExactly("key=lonely#fact@null");
        assertThat(render(sections.get(1))).containsExactly("x.properties=null#declaringFile@3");
    }

    // ---- helpers ----

    private static StructureContext ctx(int cap) {
        return new StructureContext(null, cap);
    }

    private static Artifact property(String key, Integer duplicateCount, List<Evidence> evidence) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("key", key);
        if (duplicateCount != null) {
            fields.put("duplicateOccurrenceCount", duplicateCount);
        }
        return new Artifact("config.property:" + key, "config.property", "root", key, key,
                "Configuration property " + key, key, evidence.isEmpty() ? "" : evidence.get(0).sourcePath(),
                fields, "properties", "artifacts-1", evidence);
    }

    private static Artifact withFields(Artifact base, Map<String, Object> fields) {
        return new Artifact(base.id(), base.kind(), base.module(), base.name(), base.qualifiedName(),
                base.summary(), base.searchableText(), base.sourceLocation(), fields, base.producer(),
                base.generationId(), base.evidence());
    }

    private static Evidence ev(String path, Integer line) {
        return new Evidence("properties", path, line, line, "k", "Configuration property declaration",
                Confidence.EXACT);
    }

    private static List<String> render(StructureSection section) {
        List<String> out = new ArrayList<>();
        for (StructureSectionItem item : section.items()) {
            out.add(item.label() + "=" + item.value() + "#" + item.kind() + "@" + item.line());
        }
        return out;
    }

    private static String flatten(List<StructureSection> sections) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : sections) {
            sb.append(section.name()).append('|').append(section.title()).append('\n');
            for (String line : render(section)) {
                sb.append("  ").append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
