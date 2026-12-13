package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringXmlInjectionLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void directPropertyRef_emitsSingleInjectsLinkWithKindProperty() throws Exception {
        writeXmlFixture("direct-property-ref.xml");
        List<Link> links = extractLinks();

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.id()).isEqualTo("injects:spring.bean:a:spring.bean:b:property:L4");
        assertThat(link.sourceId()).isEqualTo(ArtifactIds.springBean("a"));
        assertThat(link.targetId()).isEqualTo(ArtifactIds.springBean("b"));
        assertThat(link.type()).isEqualTo("injects");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.producer()).isEqualTo(SpringExtractionDiagnosticCodes.XML_PRODUCER);
        assertThat(link.fields()).containsEntry("injectionKind", "property");
        assertThat(link.evidence()).singleElement().satisfies(ev -> {
            assertThat(ev.producer()).isEqualTo(SpringExtractionDiagnosticCodes.XML_PRODUCER);
            assertThat(ev.sourcePath()).endsWith("direct-property-ref.xml");
            assertThat(ev.lineStart()).isEqualTo(4);
        });
    }

    @Test
    void constructorArgRef_emitsSingleInjectsLinkWithKindConstructorArg() throws Exception {
        writeXmlFixture("constructor-arg-ref.xml");
        List<Link> links = extractLinks();

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.id()).isEqualTo("injects:spring.bean:a:spring.bean:b:constructor-arg:L4");
        assertThat(link.sourceId()).isEqualTo(ArtifactIds.springBean("a"));
        assertThat(link.targetId()).isEqualTo(ArtifactIds.springBean("b"));
        assertThat(link.type()).isEqualTo("injects");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.fields()).containsEntry("injectionKind", "constructor-arg");
        assertThat(link.evidence()).singleElement().satisfies(ev -> {
            assertThat(ev.lineStart()).isEqualTo(4);
        });
    }

    @Test
    void nestedRef_emitsSingleInjectsLinkAtRefElementLine() throws Exception {
        writeXmlFixture("nested-ref.xml");
        List<Link> links = extractLinks();

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.id()).isEqualTo("injects:spring.bean:a:spring.bean:b:nested-ref:L5");
        assertThat(link.fields()).containsEntry("injectionKind", "nested-ref");
        assertThat(link.evidence()).singleElement().satisfies(ev -> {
            assertThat(ev.lineStart()).isEqualTo(5);
        });
    }

    @Test
    void refLocal_treatedAsNestedRefWithLocalAttribute() throws Exception {
        writeXmlFixture("ref-local.xml");
        List<Link> links = extractLinks();

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.id()).isEqualTo("injects:spring.bean:a:spring.bean:b:nested-ref:L5");
        assertThat(link.fields()).containsEntry("injectionKind", "nested-ref");
        assertThat(link.evidence()).singleElement().satisfies(ev -> {
            assertThat(ev.lineStart()).isEqualTo(5);
        });
    }

    @Test
    void listOfRefs_emitsTwoInjectsLinksAtRespectiveRefLines() throws Exception {
        writeXmlFixture("list-of-refs.xml");
        List<Link> links = extractLinks();

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "injects:spring.bean:c:spring.bean:a:nested-ref:L6",
                "injects:spring.bean:c:spring.bean:b:nested-ref:L7");
        assertThat(links).allSatisfy(link -> {
            assertThat(link.sourceId()).isEqualTo(ArtifactIds.springBean("c"));
            assertThat(link.fields()).containsEntry("injectionKind", "nested-ref");
        });
    }

    @Test
    void innerAnonymousBean_emitsNoLinksAndNoContextDiagnostics() throws Exception {
        writeXmlFixture("inner-anonymous-bean.xml");
        LinkContext context = buildContext();
        List<Link> links = new SpringXmlInjectionLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void valueInjection_emitsNoLinks() throws Exception {
        writeXmlFixture("value-injection.xml");
        assertThat(extractLinks()).isEmpty();
    }

    @Test
    void beanWithoutId_sourceIdUnresolvable_emitsNoLinks() throws Exception {
        writeXmlFixture("no-id-bean.xml");
        assertThat(extractLinks()).isEmpty();
    }

    @Test
    void unresolvedRef_emitsLinkAndWarnDiagnostic() throws Exception {
        writeXmlFixture("unresolved-ref.xml");
        LinkContext context = buildContext();
        List<Link> links = new SpringXmlInjectionLinkExtractor().extract(context);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.sourceId()).isEqualTo(ArtifactIds.springBean("a"));
        assertThat(link.targetId()).isEqualTo(ArtifactIds.springBean("nonexistent"));
        assertThat(link.fields()).containsEntry("injectionKind", "property");

        assertThat(context.diagnostics()).hasSize(1).singleElement().satisfies(diag -> {
            assertThat(diag.code()).isEqualTo(SpringExtractionDiagnosticCodes.XML_UNRESOLVED_REF);
            assertThat(diag.severity().name()).isEqualTo("WARN");
            assertThat(diag.details()).containsEntry("targetId", ArtifactIds.springBean("nonexistent"));
        });
    }

    private void writeXmlFixture(String fixtureName) throws IOException {
        Path dir = project.resolve("src/main/resources");
        Files.createDirectories(dir);
        try (var stream = getClass().getResourceAsStream("/fixtures/spring-xml-injection/" + fixtureName)) {
            Files.copy(stream, dir.resolve(fixtureName));
        }
    }

    private List<Artifact> extractArtifacts() {
        return new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project).artifacts();
    }

    private LinkContext buildContext() {
        ProjectProfile profile = new ProjectProfile("xml-test", project,
                List.of(), List.of(), Map.of(), List.of(), Map.of(), "xml-test-gen");
        return SpringLinkTestFixtures.context(profile, extractArtifacts());
    }

    private List<Link> extractLinks() {
        LinkContext context = buildContext();
        return new SpringXmlInjectionLinkExtractor().extract(context);
    }
}
