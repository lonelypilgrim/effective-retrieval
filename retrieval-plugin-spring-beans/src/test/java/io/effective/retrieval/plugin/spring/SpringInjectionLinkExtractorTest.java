package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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

class SpringInjectionLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void emitsConfiguredAsLinksToKnownJavaClassAndBeanFactoryMethodArtifacts() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderConfiguration.java", """
                package com.acme.orders;

                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import org.springframework.stereotype.Service;

                @Service
                class OrderService {
                }

                @Configuration
                class OrderConfiguration {
                    @Bean
                    OrderClient orderClient() {
                        return new OrderClient();
                    }
                }

                class OrderClient {
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderConfiguration"));
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.orders.OrderConfiguration", "orderClient", List.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id).containsExactly(
                "spring.bean:orderClient:configured_as:java.method:com.acme.orders.OrderConfiguration#orderClient()",
                "spring.bean:orderConfiguration:configured_as:java.class:com.acme.orders.OrderConfiguration",
                "spring.bean:orderService:configured_as:java.class:com.acme.orders.OrderService");
        Link classLink = SpringLinkTestFixtures.link(links, "spring.bean:orderService",
                "java.class:com.acme.orders.OrderService", "configured_as");
        assertThat(classLink.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(classLink.fields()).containsEntry("beanName", "orderService")
                .containsEntry("annotationType", "org.springframework.stereotype.Service")
                .containsEntry("testScope", false);
        assertThat(classLink.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderConfiguration.java");
            assertThat(evidence.lineStart()).isEqualTo(7);
            assertThat(evidence.lineEnd()).isEqualTo(7);
        });
    }

    @Test
    void doesNotFabricateConfiguredAsLinkWhenJavaTargetIsMissing() {
        Artifact bean = SpringLinkTestFixtures.springBean("spring.bean:missingService", "missingService",
                "com.acme.MissingService", Map.of());
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        LinkContext context = SpringLinkTestFixtures.context(profile, List.of(bean));

        List<Link> links = new SpringInjectionLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED);
        assertThat(context.diagnostics().getFirst().details()).containsEntry("targetJavaQualifiedName", "com.acme.MissingService");
    }
}
