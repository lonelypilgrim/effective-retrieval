package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaCallLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void extractsExactMethodAndConstructorCallsWithSourceEvidence() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/OrderDao.java", """
                package com.acme;

                public class OrderDao {
                    public OrderDao() {}
                    public String find(String id) { return id; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/OrderService.java", """
                package com.acme;

                public class OrderService {
                    private final OrderDao dao;
                    public OrderService() {
                        this.dao = new OrderDao();
                    }
                    public String load(String id) {
                        return dao.find(id);
                    }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id).containsExactly(
                "java.constructor:com.acme.OrderService#<init>():calls:java.constructor:com.acme.OrderDao#<init>():L6",
                "java.method:com.acme.OrderService#load(String):calls:java.method:com.acme.OrderDao#find(String):L9");
        Link methodLink = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.OrderService#load(String)",
                "java.method:com.acme.OrderDao#find(String)");
        assertThat(methodLink.type()).isEqualTo("calls");
        assertThat(methodLink.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(methodLink.fields()).containsEntry("callKind", "method")
                .containsEntry("targetPrecision", "exact-member")
                .containsEntry("sourcePath", "src/main/java/com/acme/OrderService.java")
                .containsEntry("resolutionReason", "unique project-local method");
        assertThat(methodLink.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("java-source");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/OrderService.java");
            assertThat(evidence.lineStart()).isEqualTo(9);
            assertThat(evidence.lineEnd()).isEqualTo(9);
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
        });
        Link constructorLink = JavaCallLinkTestFixtures.link(links,
                "java.constructor:com.acme.OrderService#<init>()",
                "java.constructor:com.acme.OrderDao#<init>()");
        assertThat(constructorLink.fields()).containsEntry("callKind", "constructor")
                .containsEntry("targetPrecision", "exact-member");
        assertThat(constructorLink.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/OrderService.java");
            assertThat(evidence.lineStart()).isEqualTo(6);
            assertThat(evidence.lineEnd()).isEqualTo(6);
        });
    }

    @Test
    void doesNotDependOnSamplePackageNamesOrFixedSampleIds() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/org/billing/BillingDao.java", """
                package org.billing;
                public class BillingDao {
                    public String load(String id) { return id; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/org/billing/BillingService.java", """
                package org.billing;
                public class BillingService {
                    private final BillingDao dao = new BillingDao();
                    public String load(String id) {
                        return dao.load(id);
                    }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        List<Artifact> artifacts = JavaCallLinkTestFixtures.artifacts(project, profile).artifacts();

        List<Link> links = new JavaCallLinkExtractor().extract(JavaCallLinkTestFixtures.linkContext(profile, artifacts));

        assertThat(links).extracting(Link::targetId).contains("java.method:org.billing.BillingDao#load(String)");
        assertThat(links).flatExtracting(link -> List.of(link.id(), link.sourceId(), link.targetId()))
                .noneMatch(value -> value.contains("com.example.orders"))
                .noneMatch(value -> value.contains("mybatis.statement"));
    }
}
