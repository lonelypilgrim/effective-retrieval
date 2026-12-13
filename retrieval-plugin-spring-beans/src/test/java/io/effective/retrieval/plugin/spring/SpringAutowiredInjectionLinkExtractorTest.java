package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAutowiredInjectionLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void emitsConstructorFieldAndMethodInjectsLinksForExplicitAutowiredOnly() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "OrderBeans.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service
                class OrderRepository {
                }

                @Service
                class AuditService {
                }

                @Service
                class OrderClient {
                }

                @Service
                class OrderService {
                    @Autowired
                    OrderService(OrderRepository repository) {
                    }

                    @Autowired
                    private AuditService auditService;

                    @Autowired
                    void setClient(OrderClient client) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.AuditService"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderClient"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id).containsExactly(
                "spring.bean:orderService:injects:spring.bean:auditService:L24",
                "spring.bean:orderService:injects:spring.bean:orderClient:L28",
                "spring.bean:orderService:injects:spring.bean:orderRepository:L21");
        assertThat(SpringLinkTestFixtures.link(links, "spring.bean:orderService",
                "spring.bean:orderRepository", "injects").fields())
                .containsEntry("injectionKind", "constructor")
                .containsEntry("injectionType", "OrderRepository")
                .containsEntry("resolvedType", "com.acme.orders.OrderRepository");
        assertThat(SpringLinkTestFixtures.link(links, "spring.bean:orderService",
                "spring.bean:auditService", "injects").fields())
                .containsEntry("injectionKind", "field");
        assertThat(SpringLinkTestFixtures.link(links, "spring.bean:orderService",
                "spring.bean:orderClient", "injects").fields())
                .containsEntry("injectionKind", "method");
    }

    @Test
    void ignoresImplicitConstructorAndExternalJdkTypes() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "ImplicitService.java", """
                package com.acme.orders;

                import java.util.List;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service
                class OrderRepository {
                }

                @Service
                class ImplicitService {
                    ImplicitService(OrderRepository repository) {
                    }

                    @Autowired
                    void setNames(List<String> names) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.ImplicitService"));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }
}
