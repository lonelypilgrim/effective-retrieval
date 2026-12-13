package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringXmlBeanExtractorEdgeTest {
    @Test
    void extractionOrderAndEvidenceAreStableAcrossRepeatedRuns(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/b.xml", """
                <beans>
                  <bean id="bBean" class="com.acme.BBean"/>
                </beans>
                """);
        write(project, "src/main/resources/a.xml", """
                <beans>
                  <bean id="aBean" class="com.acme.ABean"/>
                </beans>
                """);

        SpringXmlBeanArtifactExtractor extractor = new SpringXmlBeanArtifactExtractor();
        List<String> first = artifactSummary(extractor.extractWithDiagnostics(project).artifacts());
        List<String> second = artifactSummary(extractor.extractWithDiagnostics(project).artifacts());

        assertThat(first).containsExactly(
                "spring.bean:aBean:src/main/resources/a.xml:L2-L2",
                "spring.bean:bBean:src/main/resources/b.xml:L2-L2");
        assertThat(second).containsExactlyElementsOf(first);
    }

    @Test
    void supportsNamespaceRootReversedAttributesAliasesAndIgnoresUnrelatedXml(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/spring/context.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean class="com.acme.OrderService"
                        name="primaryOrderService, legacyOrderService;legacy2"
                        id="orderService"/>
                </beans>
                """);
        write(project, "src/main/resources/other.xml", """
                <not-spring>
                  <bean id="fake" class="com.acme.Fake"/>
                </not-spring>
                """);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(result.artifacts()).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("spring.bean:orderService");
            assertThat(artifact.fields()).containsEntry("className", "com.acme.OrderService")
                    .containsEntry("aliases", List.of("primaryOrderService", "legacyOrderService", "legacy2"));
            assertThat(artifact.searchableText()).contains("orderService", "primaryOrderService", "legacy2");
        });
        assertThat(result.injectionLinks()).isEmpty();
    }

    @Test
    void skipsIncompleteBeansWithDiagnosticsAndNoGuessedArtifacts(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/spring/incomplete.xml", """
                <beans>
                  <bean class="com.acme.AliasOnly" name="aliasOnly"/>
                  <bean id="missingClass"/>
                </beans>
                """);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.injectionLinks()).isEmpty();
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .extracting(diagnostic -> diagnostic.details().get("missingAttributes") + ":"
                        + diagnostic.details().get("lineStart") + "-" + diagnostic.details().get("lineEnd"))
                .containsExactly("[id]:2-2", "[class]:3-3");
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .extracting(diagnostic -> diagnostic.details().get("legacyCode"))
                .containsExactly("spring.xml_missing_required_attribute", "spring.xml_missing_required_attribute");
    }

    @Test
    void usesConfiguredResourceRootsOrFallbackWithExplicitDiagnostics(@TempDir Path project) throws Exception {
        write(project, "config/spring/context.xml", """
                <beans>
                  <bean id="configuredBean" class="com.acme.ConfiguredBean"/>
                </beans>
                """);
        write(project, "src/main/resources/fallback.xml", """
                <beans>
                  <bean id="fallbackBean" class="com.acme.FallbackBean"/>
                </beans>
                """);
        SpringXmlBeanArtifactExtractor extractor = new SpringXmlBeanArtifactExtractor();

        SpringXmlExtractionResult configured = extractor.extractWithDiagnostics(project, profile(project, "config"));
        SpringXmlExtractionResult fallback = extractor.extractWithDiagnostics(project);

        assertThat(configured.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:configuredBean");
        assertThat(configured.diagnostics()).isEmpty();
        assertThat(configured.injectionLinks()).isEmpty();
        assertThat(fallback.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:fallbackBean");
        assertThat(fallback.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(fallback.injectionLinks()).isEmpty();
        assertThat(fallback.diagnostics().getFirst().details())
                .containsEntry("path", "src/main/resources")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("configuredKey", "resources")
                .containsEntry("legacyCode", "spring.source_root_fallback");
    }

    @Test
    void supportsStandardAndLegacyResourceRootKeys(@TempDir Path project) throws Exception {
        write(project, "custom/resources/context.xml", """
                <beans>
                  <bean id="mainResourceBean" class="com.acme.MainResourceBean"/>
                </beans>
                """);
        write(project, "custom/test-resources/test-context.xml", """
                <beans>
                  <bean id="testResourceBean" class="com.acme.TestResourceBean"/>
                </beans>
                """);
        ProjectProfile profile = new ProjectProfile("spring-xml-standard-roots", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                "resource.main", List.of("custom/resources"),
                "testResources", List.of("custom/test-resources")), "spring-xml-standard-roots-generation");

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("spring.bean:mainResourceBean", "spring.bean:testResourceBean");
    }

    @Test
    void existingEmptyConfiguredResourceRootReturnsNoArtifactsAndNoDiagnostics(@TempDir Path project)
            throws Exception {
        Files.createDirectories(project.resolve("empty/resources"));

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile(project, "empty/resources"));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.injectionLinks()).isEmpty();
    }

    @Test
    void reportsMalformedAndReadFailureFilesWhileContinuingWithValidFiles(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/valid.xml", """
                <beans>
                  <bean id="validBean" class="com.acme.ValidBean"/>
                </beans>
                """);
        write(project, "src/main/resources/broken.xml", """
                <beans>
                  <bean id="broken" class="com.acme.Broken">
                </beans>
                """);
        Files.createDirectories(project.resolve("src/main/resources/unreadable.xml"));

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:validBean");
        assertThat(result.injectionLinks()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                        SpringExtractionDiagnosticCodes.PARSE_FAILURE,
                        SpringExtractionDiagnosticCodes.READ_FAILURE);
        assertThat(result.diagnostics().get(1).sourceLocation()).isEqualTo("src/main/resources/broken.xml");
        assertThat(result.diagnostics().get(2).sourceLocation()).isEqualTo("src/main/resources/unreadable.xml");
        assertThat(result.diagnostics().get(1).details())
                .containsEntry("path", "src/main/resources/broken.xml")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("legacyCode", "spring.parse_failure");
        assertThat(result.diagnostics().get(2).details())
                .containsEntry("path", "src/main/resources/unreadable.xml")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("legacyCode", "spring.read_failure");
    }

    @Test
    void doesNotResolveExternalDtdResources(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/xxe.xml", """
                <!DOCTYPE beans SYSTEM "file:///definitely/not/available.dtd">
                <beans>
                  <bean id="safeBean" class="com.acme.SafeBean"/>
                </beans>
                """);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("spring.bean:safeBean");
            assertThat(artifact.kind()).isEqualTo("spring.bean");
            assertThat(artifact.qualifiedName()).isEqualTo("com.acme.SafeBean");
            assertThat(artifact.fields()).containsEntry("className", "com.acme.SafeBean");
            assertThat(artifact.evidence().getFirst().sourcePath()).isEqualTo("src/main/resources/xxe.xml");
        });
        assertThat(result.injectionLinks()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
    }

    private Path write(Path project, String relativePath, String xml) throws Exception {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, xml);
        return file;
    }

    private ProjectProfile profile(Path project, String resourceRoot) {
        return new ProjectProfile("spring-xml-test", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("resources", List.of(resourceRoot)), "spring-xml-test-generation");
    }

    private List<String> artifactSummary(List<Artifact> artifacts) {
        return artifacts.stream()
                .map(artifact -> {
                    var evidence = artifact.evidence().getFirst();
                    return artifact.id() + ":" + evidence.sourcePath() + ":L"
                            + evidence.lineStart() + "-L" + evidence.lineEnd();
                })
                .toList();
    }
}
