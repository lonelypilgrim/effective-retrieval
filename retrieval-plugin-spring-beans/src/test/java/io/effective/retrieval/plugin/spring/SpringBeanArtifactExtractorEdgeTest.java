package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringBeanArtifactExtractorEdgeTest {
    @TempDir
    Path project;

    @Test
    void ignoresCommentsStringsRoutesAndSimpleNamesWithoutSpringImports() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "FalsePositive.java", """
                package com.acme.orders;

                @Service
                class FalsePositive {
                    String text = "bean orderService route GET /orders/{id}";
                    // bean commentService
                    // route POST /orders
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED);
    }

    @Test
    void reportsMetaAnnotationsAndUnsupportedBeanMethodsWithoutEmittingBeans() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "UnsupportedSpring.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Bean;
                import org.springframework.stereotype.Service;

                @Service
                @interface DomainService {
                }

                @DomainService
                class DomainOrderService {
                }

                class ComponentWithBeanMethod {
                    @Bean
                    Object unsupportedClient() {
                        return new Object();
                    }

                    @Bean
                    void voidBean() {
                    }
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id).doesNotContain(
                "spring.bean:domainOrderService",
                "spring.bean:unsupportedClient",
                "spring.bean:voidBean");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        SpringExtractionDiagnosticCodes.META_ANNOTATION_UNSUPPORTED,
                        SpringExtractionDiagnosticCodes.BEAN_METHOD_UNSUPPORTED,
                        SpringExtractionDiagnosticCodes.BEAN_METHOD_UNSUPPORTED);
    }

    @Test
    void emitsCollisionSafeIdsAndDiagnosticsForDuplicateBeanNamesAndAliases() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "DuplicateBeans.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service("orderService")
                class FirstOrderService {
                }

                @Service("orderService")
                class SecondOrderService {
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly(
                        "spring.bean:orderService@src_main_java_com_acme_orders_DuplicateBeans_java_L5",
                        "spring.bean:orderService@src_main_java_com_acme_orders_DuplicateBeans_java_L9");
        assertThat(result.artifacts()).extracting(artifact -> artifact.fields().get("beanName"))
                .containsExactly("orderService", "orderService");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_NAME);
    }

    @Test
    void emitsDuplicateAliasDiagnosticsWithoutCreatingAliasArtifacts() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "DuplicateAliases.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                class DuplicateAliases {
                    @Bean(name = {"primaryClient", "sharedClient"})
                    Object primaryClient() {
                        return new Object();
                    }

                    @Bean(name = {"archiveClient", "sharedClient"})
                    Object archiveClient() {
                        return new Object();
                    }
                }
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrder(
                        "spring.bean:duplicateAliases",
                        "spring.bean:primaryClient",
                        "spring.bean:archiveClient");
        assertThat(result.artifacts()).extracting(Artifact::id)
                .doesNotContain("spring.bean:sharedClient");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_ALIAS);
        assertThat(result.diagnostics().getFirst().details()).containsEntry("alias", "sharedClient");
    }

    @Test
    void isolatesParseFailureFromValidFiles() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "ValidService.java", """
                package com.acme.orders;

                import org.springframework.stereotype.Service;

                @Service
                class ValidService {
                }
                """);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "Broken.java", """
                package com.acme.orders;
                class Broken {
                """);

        SpringAnnotationExtractionResult result = new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, SpringAnnotationTestFixtures.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("spring.bean:validService");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.PARSE_FAILURE);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("path", "src/main/java/com/acme/orders/Broken.java")
                .containsEntry("rootKind", "java.source")
                .containsEntry("legacyCode", "spring.parse_failure");
    }
}
