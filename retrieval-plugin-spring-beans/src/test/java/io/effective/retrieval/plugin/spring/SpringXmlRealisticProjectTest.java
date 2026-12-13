package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringXmlRealisticProjectTest {
    @TempDir
    Path project;

    @Test
    void extractsOnlySpringBeansDocumentsFromConfiguredMainAndTestResourceRoots() throws Exception {
        write("config/main/spring/orders.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="orderService"
                        class="com.acme.orders.OrderService"
                        name="primaryOrderService legacyOrderService"/>
                  <bean id="orderRepository" class="com.acme.orders.OrderRepository"/>
                </beans>
                """);
        write("config/test/spring/orders-test.xml", """
                <beans>
                  <bean id="orderTestFixture" class="com.acme.orders.OrderTestFixture"/>
                </beans>
                """);
        write("config/main/not-spring.xml", """
                <configuration>
                  <bean id="fake" class="com.acme.Fake"/>
                </configuration>
                """);
        ProjectProfile profile = new ProjectProfile("xml-realistic", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(
                "resource.main", List.of("config/main"),
                "resource.test", List.of("config/test")), "xml-realistic-generation");

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("spring.bean:orderService", "spring.bean:orderRepository",
                        "spring.bean:orderTestFixture");
        Artifact orderService = artifact(result.artifacts(), "spring.bean:orderService");
        assertThat(orderService.module()).isEqualTo("root");
        assertThat(orderService.name()).isEqualTo("orderService");
        assertThat(orderService.qualifiedName()).isEqualTo("com.acme.orders.OrderService");
        assertThat(orderService.sourceLocation()).isEqualTo("config/main/spring/orders.xml");
        assertThat(orderService.fields()).containsEntry("className", "com.acme.orders.OrderService")
                .containsEntry("xmlSource", "spring-xml");
        assertThat(orderService.fields().get("aliases")).asList()
                .containsExactly("primaryOrderService", "legacyOrderService");
        assertThat(orderService.searchableText())
                .contains("orderService", "OrderService", "primaryOrderService", "legacyOrderService");
        assertThat(orderService.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo("config/main/spring/orders.xml");
            assertThat(evidence.lineStart()).isEqualTo(2);
            assertThat(evidence.lineEnd()).isEqualTo(4);
            assertThat(evidence.confidence().name()).isEqualTo("EXACT");
        });
        assertThat(artifact(result.artifacts(), "spring.bean:orderTestFixture").sourceLocation())
                .isEqualTo("config/test/spring/orders-test.xml");
    }

    @Test
    void fallbackAndConfiguredRootDiagnosticsIncludeStableOperationalDetails() throws Exception {
        write("src/main/resources/spring/orders.xml", """
                <beans>
                  <bean id="fallbackService" class="com.acme.FallbackService"/>
                </beans>
                """);
        ProjectProfile missing = new ProjectProfile("xml-missing", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(
                "resources", List.of("missing/resources"),
                "resource.test", List.of("../outside")), "xml-missing-generation");

        SpringXmlExtractionResult fallback = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);
        SpringXmlExtractionResult missingResult = new SpringXmlBeanArtifactExtractor()
                .extractWithDiagnostics(project, missing);

        assertThat(fallback.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:fallbackService");
        assertThat(fallback.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
            assertThat(diagnostic.details()).containsEntry("path", "src/main/resources")
                    .containsEntry("rootKind", "resource.main")
                    .containsEntry("configuredKey", "resources")
                    .containsEntry("legacyCode", "spring.source_root_fallback");
        });
        assertThat(missingResult.artifacts()).isEmpty();
        assertThat(missingResult.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(missingResult.diagnostics().get(0).sourceLocation()).isEqualTo("missing/resources");
        assertThat(missingResult.diagnostics().get(1).sourceLocation()).endsWith("/outside");
        assertThat(missingResult.diagnostics()).allSatisfy(diagnostic ->
                assertThat(diagnostic.details()).containsEntry("legacyCode", "spring.source_root_missing"));
    }

    @Test
    void reportsEachIncompleteBeanElementWithoutCreatingPartialArtifacts() throws Exception {
        write("src/main/resources/spring/incomplete.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean name="onlyAlias"/>
                  <bean id="missingClass"/>
                  <bean class="com.acme.MissingId"/>
                  <bean id="complete" class="com.acme.Complete"/>
                </beans>
                """);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:complete");
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(
                        SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .extracting(diagnostic -> diagnostic.details().get("missingAttributes") + ":"
                        + diagnostic.details().get("lineStart") + "-" + diagnostic.details().get("lineEnd"))
                .containsExactly("[id, class]:2-2", "[class]:3-3", "[id]:4-4");
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(
                        SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.affectedArtifactIds()).isEmpty();
                    assertThat(diagnostic.details()).containsEntry("element", "bean")
                            .containsEntry("path", "src/main/resources/spring/incomplete.xml")
                            .containsEntry("legacyCode", "spring.xml_missing_required_attribute");
                });
    }

    @Test
    void skipsGeneratedXmlAndContinuesAfterMalformedSpringXml() throws Exception {
        write("src/main/resources/spring/valid.xml", """
                <beans>
                  <bean id="validService" class="com.acme.ValidService"/>
                </beans>
                """);
        write("src/main/resources/spring/broken.xml", """
                <beans>
                  <bean id="broken" class="com.acme.Broken">
                </beans>
                """);
        write("target/generated-resources/spring/generated.xml", """
                <beans>
                  <bean id="generatedService" class="com.acme.GeneratedService"/>
                </beans>
                """);
        ProjectProfile profile = new ProjectProfile("xml-generated", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of("resources", List.of("src/main/resources", "target/generated-resources")),
                "xml-generated-generation");

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:validService");
        assertThat(result.artifacts()).extracting(Artifact::id).doesNotContain("spring.bean:generatedService");
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SpringExtractionDiagnosticCodes.PARSE_FAILURE);
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/resources/spring/broken.xml");
            assertThat(diagnostic.details()).containsEntry("path", "src/main/resources/spring/broken.xml")
                    .containsEntry("rootKind", "resource.main")
                    .containsEntry("legacyCode", "spring.parse_failure");
            assertThat(String.valueOf(diagnostic.details().get("message"))).contains("end-tag");
        });
    }

    @Test
    void externalDtdAndNamespacesDoNotEscapeLocalParsing() throws Exception {
        write("src/main/resources/spring/secure.xml", """
                <!DOCTYPE beans SYSTEM "file:///definitely/not/read.dtd">
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="secureService" class="com.acme.SecureService"/>
                </beans>
                """);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("spring.bean:secureService");
            assertThat(artifact.qualifiedName()).isEqualTo("com.acme.SecureService");
            assertThat(artifact.evidence().getFirst().sourcePath())
                    .isEqualTo("src/main/resources/spring/secure.xml");
            assertThat(artifact.evidence().getFirst().lineStart()).isEqualTo(3);
        });
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
    }

    @Test
    void injectionLinksAreExtractedFromMultiFileProjectWithResolvedAndUnresolvedRefs() throws Exception {
        write("src/main/resources/context.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="orderService" class="com.acme.orders.OrderService">
                    <property name="repository" ref="orderRepository"/>
                    <constructor-arg ref="eventBus"/>
                  </bean>
                  <bean id="orderRepository" class="com.acme.orders.OrderRepository"/>
                </beans>
                """);

        SpringXmlExtractionResult artifactResult = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);
        assertThat(artifactResult.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrder("spring.bean:orderService", "spring.bean:orderRepository");

        ProjectProfile profile = new ProjectProfile("realistic-xml", project,
                List.of(), List.of(), Map.of(), List.of(), Map.of(), "realistic-gen");
        LinkContext context = SpringLinkTestFixtures.context(profile, artifactResult.artifacts());
        List<Link> links = new SpringXmlInjectionLinkExtractor().extract(context);

        assertThat(links).extracting(Link::sourceId).containsOnly("spring.bean:orderService");
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("spring.bean:orderRepository", "spring.bean:eventBus");
        assertThat(links).filteredOn(l -> "property".equals(l.fields().get("injectionKind")))
                .extracting(Link::targetId).containsExactly("spring.bean:orderRepository");
        assertThat(links).filteredOn(l -> "constructor-arg".equals(l.fields().get("injectionKind")))
                .extracting(Link::targetId).containsExactly("spring.bean:eventBus");

        assertThat(context.diagnostics()).hasSize(1).singleElement().satisfies(diag -> {
            assertThat(diag.code()).isEqualTo(SpringExtractionDiagnosticCodes.XML_UNRESOLVED_REF);
            assertThat(diag.details()).containsEntry("targetId", "spring.bean:eventBus");
        });
    }

    private Path write(String relativePath, String content) throws Exception {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }
}
