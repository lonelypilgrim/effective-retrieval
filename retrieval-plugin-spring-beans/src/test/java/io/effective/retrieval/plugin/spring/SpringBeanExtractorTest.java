package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringBeanExtractorTest {
    @TempDir
    Path project;

    @Test
    void extractsDirectStereotypeAndBeanMethodArtifactsWithAliasesAndEvidence() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class OrderService {
                }
                """);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderConfiguration.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                class OrderConfiguration {
                    @Bean(name = {"primaryOrderClient", "legacyOrderClient"})
                    OrderClient primaryOrderClient() {
                        return new OrderClient();
                    }
                }

                class OrderClient {
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                SpringExtractionDiagnosticCodes.PARSE_FAILURE,
                SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED);
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrder(
                        "spring.bean:orderService",
                        "spring.bean:orderConfiguration",
                        "spring.bean:primaryOrderClient");
        Artifact service = artifact(result.artifacts(), "spring.bean:orderService");
        assertThat(service.name()).isEqualTo("orderService");
        assertThat(service.qualifiedName()).isEqualTo("com.acme.orders.OrderService");
        assertThat(service.fields()).containsEntry("beanName", "orderService")
                .containsEntry("beanSourceKind", "stereotype_class")
                .containsEntry("declaringClass", "com.acme.orders.OrderService")
                .containsEntry("targetJavaQualifiedName", "com.acme.orders.OrderService")
                .containsEntry("annotationType", "org.springframework.stereotype.Service")
                .containsEntry("sourceRoot", "src/main/java")
                .containsEntry("testScope", false);
        assertThat(service.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderService.java");
            assertThat(evidence.lineStart()).isEqualTo(5);
            assertThat(evidence.reason()).isEqualTo("Spring annotation bean orderService");
        });
        Artifact beanMethod = artifact(result.artifacts(), "spring.bean:primaryOrderClient");
        assertThat(beanMethod.fields()).containsEntry("beanName", "primaryOrderClient")
                .containsEntry("beanSourceKind", "bean_method")
                .containsEntry("declaringClass", "com.acme.orders.OrderConfiguration")
                .containsEntry("factoryMethod", "primaryOrderClient")
                .containsEntry("returnType", "OrderClient")
                .containsEntry("testScope", false);
        assertThat(beanMethod.fields().get("aliases")).asList().containsExactly("legacyOrderClient");
        assertThat(beanMethod.searchableText()).contains("primaryOrderClient", "legacyOrderClient",
                "com.acme.orders.OrderConfiguration", "OrderClient");
    }

    @Test
    void marksTestSourceBeansWithTestScope() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/test/java", "com/acme/orders", "TestOrderConfiguration.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Configuration;

                @Configuration("testOrderConfiguration")
                class TestOrderConfiguration {
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:testOrderConfiguration");
        assertThat(result.artifacts().getFirst().fields()).containsEntry("testScope", true)
                .containsEntry("sourceRoot", "src/test/java");
    }

    @Test
    void usesStandardJavaRootKindsWithoutFallbackDiagnostics() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "custom/main", "com/acme/orders", "MainService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class MainService {
                }
                """);
        SpringAnnotationTestFixtures.writeJava(project, "custom/test", "com/acme/orders", "TestService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class TestService {
                }
                """);
        ProjectProfile profile = new ProjectProfile("spring-standard-roots", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                "java.source", List.of("custom/main"),
                "java.test", List.of("custom/test")), "spring-standard-roots-generation");

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("spring.bean:mainService", "spring.bean:testService");
        assertThat(artifact(result.artifacts(), "spring.bean:mainService").fields())
                .containsEntry("sourceRoot", "custom/main")
                .containsEntry("testScope", false);
        assertThat(artifact(result.artifacts(), "spring.bean:testService").fields())
                .containsEntry("sourceRoot", "custom/test")
                .containsEntry("testScope", true);
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }
}
