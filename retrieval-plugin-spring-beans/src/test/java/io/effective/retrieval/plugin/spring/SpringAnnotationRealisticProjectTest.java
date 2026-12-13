package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAnnotationRealisticProjectTest {
    @TempDir
    Path project;

    @Test
    void recoversBlankLegacyStereotypeNamesAndKeepsTheirSourceWitnesses() throws Exception {
        String sourcePath = "src/test/java/org/springframework/context/annotation/AnnotationBeanNameGeneratorTests.java";
        // Minimized from Spring 3.0 RC2's AnnotationBeanNameGeneratorTests at e3b58bf6.
        SpringAnnotationTestFixtures.writeJava(project, "src/test/java",
                "org/springframework/context/annotation", "AnnotationBeanNameGeneratorTests.java", """
                package org.springframework.context.annotation;

                import org.springframework.stereotype.Component;

                class AnnotationBeanNameGeneratorTests {
                    @Component("walden")
                    private static class ComponentWithName {}

                    @Component(" ")
                    private static class ComponentWithBlankName {}

                    @Component(value = "")
                    private static class ComponentWithEmptyName {}

                    @Component
                    private static class AnonymousComponent {}
                }
                """);
        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "spring.bean:anonymousComponent",
                "spring.bean:componentWithBlankName",
                "spring.bean:componentWithEmptyName",
                "spring.bean:walden");
        Artifact blank = artifact(result.artifacts(), "spring.bean:componentWithBlankName");
        assertThat(blank.qualifiedName()).isEqualTo(
                "org.springframework.context.annotation.AnnotationBeanNameGeneratorTests.ComponentWithBlankName");
        assertThat(blank.fields()).containsEntry("beanSourceKind", "stereotype_class")
                .containsEntry("testScope", true).containsEntry("aliases", List.of());
        assertExactAnnotationEvidence(blank, sourcePath, 9);
        assertExactAnnotationEvidence(artifact(result.artifacts(), "spring.bean:componentWithEmptyName"),
                sourcePath, 12);
        assertExactAnnotationEvidence(artifact(result.artifacts(), "spring.bean:walden"), sourcePath, 6);
    }

    private void assertExactAnnotationEvidence(Artifact bean, String sourcePath, int line) {
        assertThat(bean.sourceLocation()).isEqualTo(sourcePath);
        assertThat(bean.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo(sourcePath);
            assertThat(evidence.lineStart()).isEqualTo(line);
            assertThat(evidence.lineEnd()).isEqualTo(line);
            assertThat(evidence.confidence().name()).isEqualTo("EXACT");
            assertThat(evidence.precision().name()).isEqualTo("EXACT_RANGE");
        });
    }

    @Test
    void extractsRealisticMainAndTestBeansWithExactFieldsAndEvidence() throws Exception {
        writeOrderController();
        writeOrderService();
        writeRepository();
        writeOrderConfiguration();
        SpringAnnotationTestFixtures.writeJava(project, "src/test/java", "com/acme/orders", "OrderSliceConfig.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Configuration;

                @Configuration("orderSliceConfig")
                class OrderSliceConfig {
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly(
                        "spring.bean:auditClient",
                        "spring.bean:orderController",
                        "spring.bean:orderRepository",
                        "spring.bean:orderService",
                        "spring.bean:orderSliceConfig",
                        "spring.bean:springOrderConfiguration");
        Artifact controller = artifact(result.artifacts(), "spring.bean:orderController");
        assertThat(controller.kind()).isEqualTo("spring.bean");
        assertThat(controller.module()).isEqualTo("root");
        assertThat(controller.name()).isEqualTo("orderController");
        assertThat(controller.qualifiedName()).isEqualTo("com.acme.orders.OrderController");
        assertThat(controller.sourceLocation()).isEqualTo("src/main/java/com/acme/orders/OrderController.java");
        assertThat(controller.fields()).containsEntry("beanName", "orderController")
                .containsEntry("beanSourceKind", "stereotype_class")
                .containsEntry("declaringClass", "com.acme.orders.OrderController")
                .containsEntry("targetJavaQualifiedName", "com.acme.orders.OrderController")
                .containsEntry("annotationType", "org.springframework.web.bind.annotation.RestController")
                .containsEntry("sourceRoot", "src/main/java")
                .containsEntry("testScope", false);
        assertThat(controller.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderController.java");
            assertThat(evidence.lineStart()).isEqualTo(6);
            assertThat(evidence.lineEnd()).isEqualTo(6);
            assertThat(evidence.confidence().name()).isEqualTo("EXACT");
        });

        Artifact auditClient = artifact(result.artifacts(), "spring.bean:auditClient");
        assertThat(auditClient.fields()).containsEntry("beanName", "auditClient")
                .containsEntry("beanSourceKind", "bean_method")
                .containsEntry("declaringClass", "com.acme.orders.SpringOrderConfiguration")
                .containsEntry("factoryMethod", "auditClient")
                .containsEntry("returnType", "AuditClient")
                .containsEntry("returnTypeQualifiedName", "com.acme.orders.AuditClient")
                .containsEntry("targetJavaQualifiedName", "com.acme.orders.SpringOrderConfiguration#auditClient()")
                .containsEntry("annotationType", "org.springframework.context.annotation.Bean");
        assertThat(auditClient.fields().get("aliases")).asList().containsExactly("legacyAuditClient");
        assertThat(auditClient.searchableText())
                .contains("auditClient", "legacyAuditClient", "SpringOrderConfiguration", "AuditClient");

        Artifact testConfig = artifact(result.artifacts(), "spring.bean:orderSliceConfig");
        assertThat(testConfig.fields()).containsEntry("sourceRoot", "src/test/java")
                .containsEntry("testScope", true);
        assertThat(testConfig.evidence().getFirst().sourcePath())
                .isEqualTo("src/test/java/com/acme/orders/OrderSliceConfig.java");
    }

    @Test
    void resolvesConfiguredSourceRootsAndReportsMissingEscapingAndFallbackRoots() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "custom/main", "com/acme/orders", "CustomService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class CustomService {
                }
                """);
        SpringAnnotationTestFixtures.writeJava(project, "target/generated-sources", "com/acme/orders", "GeneratedService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class GeneratedService {
                }
                """);
        ProjectProfile configured = new ProjectProfile("spring-roots", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(
                "java.source", List.of("custom/main", "missing/main", "../outside"),
                "generated.source", List.of("target/generated-sources")), "spring-roots-generation");

        SpringAnnotationExtractionResult configuredResult = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, configured);
        SpringAnnotationExtractionResult fallbackResult = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, new ProjectProfile("spring-empty", project, List.of(), List.of(),
                        Map.of(), List.of(), Map.of(), "spring-empty-generation"));

        assertThat(configuredResult.artifacts()).extracting(Artifact::id)
                .containsExactly("spring.bean:customService");
        assertThat(configuredResult.artifacts()).extracting(Artifact::id)
                .doesNotContain("spring.bean:generatedService");
        assertThat(configuredResult.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(configuredResult.diagnostics().get(0).sourceLocation()).isEqualTo("missing/main");
        assertThat(configuredResult.diagnostics().get(1).sourceLocation()).endsWith("/outside");
        assertThat(configuredResult.diagnostics()).allSatisfy(diagnostic -> {
            assertThat(diagnostic.details()).containsEntry("legacyCode", "spring.source_root_missing");
            assertThat(diagnostic.details()).containsKey("configuredKey");
        });
        assertThat(fallbackResult.artifacts()).isEmpty();
        assertThat(fallbackResult.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
            assertThat(diagnostic.details()).containsEntry("path", "src/main/java")
                    .containsEntry("rootKind", "java.source")
                    .containsEntry("configuredKey", "java")
                    .containsEntry("legacyCode", "spring.source_root_fallback");
        });
    }

    @Test
    void extractsConfiguredAsAndExplicitInjectionLinksForRealisticBeanGraph() throws Exception {
        writeOrderController();
        writeOrderService();
        writeRepository();
        writeOrderConfiguration();
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderController"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.SpringOrderConfiguration"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.AuditClient"));
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.orders.SpringOrderConfiguration", "auditClient",
                List.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context);
        List<Link> injects = links.stream().filter(link -> link.type().equals("injects")).toList();
        List<Link> configuredAs = links.stream().filter(link -> link.type().equals("configured_as")).toList();

        assertThat(context.diagnostics()).isEmpty();
        assertThat(configuredAs).extracting(Link::sourceId, Link::targetId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("spring.bean:auditClient",
                                "java.method:com.acme.orders.SpringOrderConfiguration#auditClient()"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderController",
                                "java.class:com.acme.orders.OrderController"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderRepository",
                                "java.class:com.acme.orders.OrderRepository"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderService",
                                "java.class:com.acme.orders.OrderService"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:springOrderConfiguration",
                                "java.class:com.acme.orders.SpringOrderConfiguration"));
        assertThat(injects).extracting(Link::sourceId, Link::targetId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderController", "spring.bean:orderService"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderService", "spring.bean:orderRepository"),
                        org.assertj.core.groups.Tuple.tuple("spring.bean:orderService", "spring.bean:auditClient"));
        Link constructor = link(injects, "spring.bean:orderController", "spring.bean:orderService");
        assertThat(constructor.confidence().name()).isEqualTo("EXACT");
        assertThat(constructor.fields()).containsEntry("injectionKind", "constructor")
                .containsEntry("injectionType", "OrderService")
                .containsEntry("resolvedType", "com.acme.orders.OrderService")
                .containsEntry("testScope", false);
        assertThat(constructor.evidence().getFirst().sourcePath())
                .isEqualTo("src/main/java/com/acme/orders/OrderController.java");

        Link methodQualifier = link(injects, "spring.bean:orderService", "spring.bean:auditClient");
        assertThat(methodQualifier.fields()).containsEntry("injectionKind", "method")
                .containsEntry("injectionType", "AuditClient")
                .containsEntry("qualifier", "legacyAuditClient")
                .containsEntry("resolvedType", "com.acme.orders.AuditClient");
    }

    @Test
    void reportsAmbiguousDuplicateAliasesWithoutGuessingInjectionTargets() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "DuplicateAliasGraph.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.beans.factory.annotation.Qualifier;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import org.springframework.stereotype.Service;

                @Configuration
                class DuplicateAliasGraph {
                    @Bean(name = {"primaryAudit", "audit"})
                    AuditClient primaryAudit() {
                        return new AuditClient();
                    }

                    @Bean(name = {"secondaryAudit", "audit"})
                    AuditClient secondaryAudit() {
                        return new AuditClient();
                    }
                }

                @Service
                class AuditConsumer {
                    @Autowired
                    @Qualifier("audit")
                    void setAudit(AuditClient auditClient) {
                    }
                }

                class AuditClient {
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        SpringAnnotationExtractionResult extraction = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile);
        List<Artifact> artifacts = new ArrayList<>(extraction.artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.DuplicateAliasGraph"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.AuditConsumer"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.AuditClient"));
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.orders.DuplicateAliasGraph", "primaryAudit",
                List.of()));
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.orders.DuplicateAliasGraph", "secondaryAudit",
                List.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> injects = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(extraction.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_ALIAS);
        assertThat(extraction.diagnostics().getFirst().details()).containsEntry("alias", "audit");
        assertThat(injects).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS);
            assertThat(diagnostic.details()).containsEntry("qualifier", "audit");
            assertThat(diagnostic.details().get("candidateIds")).asList()
                    .containsExactly("spring.bean:primaryAudit", "spring.bean:secondaryAudit");
        });
    }

    @Test
    void ignoresExternalAndPrimitiveAutowiredParametersWithoutDiagnostics() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "ExternalOnlyService.java", """
                package com.acme.orders;

                import java.time.Clock;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service
                class ExternalOnlyService {
                    @Autowired
                    void configure(Clock clock, int retryCount, String label) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.ExternalOnlyService"));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> injects = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(injects).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    private void writeOrderController() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderController.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.web.bind.annotation.RestController;

                @RestController("orderController")
                class OrderController {
                    @Autowired
                    OrderController(OrderService orderService) {
                    }
                }
                """);
    }

    private void writeOrderService() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderService.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.beans.factory.annotation.Qualifier;
                import org.springframework.stereotype.Service;

                @Service
                class OrderService {
                    @Autowired
                    private OrderRepository repository;

                    @Autowired
                    @Qualifier("legacyAuditClient")
                    void setAudit(AuditClient auditClient) {
                    }
                }
                """);
    }

    private void writeRepository() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderRepository.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Repository;

                @Repository
                class OrderRepository {
                }
                """);
    }

    private void writeOrderConfiguration() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "SpringOrderConfiguration.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                class SpringOrderConfiguration {
                    @Bean(name = {"auditClient", "legacyAuditClient"})
                    AuditClient auditClient() {
                        return new AuditClient();
                    }
                }

                class AuditClient {
                }
                """);
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }

    private Link link(List<Link> links, String sourceId, String targetId) {
        return links.stream()
                .filter(link -> link.sourceId().equals(sourceId))
                .filter(link -> link.targetId().equals(targetId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing link " + sourceId + " -> " + targetId));
    }
}
