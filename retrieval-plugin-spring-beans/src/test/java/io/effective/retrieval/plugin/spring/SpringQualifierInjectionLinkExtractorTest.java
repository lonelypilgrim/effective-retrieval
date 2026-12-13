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

class SpringQualifierInjectionLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void qualifierResolvesCanonicalBeanNameAndAliasForSameTypeCandidates() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "QualifiedBeans.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.beans.factory.annotation.Qualifier;
                import org.springframework.stereotype.Service;

                @Service("primaryOrderRepository")
                class OrderRepository {
                }

                @Service("archiveOrderRepository")
                class ArchiveOrderRepository extends OrderRepository {
                }

                @Service
                class OrderService {
                    @Autowired
                    @Qualifier("archive")
                    private OrderRepository repository;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.ArchiveOrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        Artifact archive = artifacts.stream()
                .filter(artifact -> artifact.id().equals("spring.bean:archiveOrderRepository"))
                .findFirst()
                .orElseThrow();
        artifacts.remove(archive);
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:archiveOrderRepository", "archiveOrderRepository",
                "com.acme.orders.OrderRepository", Map.of("aliases", List.of("archive"))));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:orderService:injects:spring.bean:archiveOrderRepository:L17");
        assertThat(links.getFirst().fields()).containsEntry("qualifier", "archive")
                .containsEntry("resolvedType", "com.acme.orders.OrderRepository");
    }

    @Test
    void emitsDiagnosticsAndNoLinksForUnresolvedQualifierAndAmbiguousType() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "AmbiguousBeans.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.beans.factory.annotation.Qualifier;
                import org.springframework.stereotype.Service;

                @Service("firstRepository")
                class FirstRepository extends OrderRepository {
                }

                @Service("secondRepository")
                class SecondRepository extends OrderRepository {
                }

                class OrderRepository {
                }

                @Service
                class OrderService {
                    @Autowired
                    private OrderRepository repository;

                    @Autowired
                    @Qualifier("missingRepository")
                    void setOther(OrderRepository repository) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.FirstRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.SecondRepository"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        artifacts.removeIf(artifact -> artifact.id().equals("spring.bean:firstRepository")
                || artifact.id().equals("spring.bean:secondRepository"));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:firstRepository", "firstRepository",
                "com.acme.orders.OrderRepository", Map.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:secondRepository", "secondRepository",
                "com.acme.orders.OrderRepository", Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code).containsExactly(
                SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                SpringExtractionDiagnosticCodes.QUALIFIER_UNRESOLVED);
        assertThat(context.diagnostics().getFirst().details())
                .containsEntry("targetType", "com.acme.orders.OrderRepository");
        assertThat(context.diagnostics().get(1).details())
                .containsEntry("qualifier", "missingRepository");
    }
}
