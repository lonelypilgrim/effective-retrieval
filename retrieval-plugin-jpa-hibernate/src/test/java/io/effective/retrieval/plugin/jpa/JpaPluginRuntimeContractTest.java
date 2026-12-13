package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaPluginRuntimeContractTest {
    @Test
    void artifactExtractorEmitsDiagnosticsIntoExtractionContext(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "BrokenEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.Entity;

                @Entity
                class BrokenEntity {
                """);
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ProjectProfile profile = JpaFixtureProject.profile(project);
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(artifacts).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.PARSE_FAILED);
            assertThat(diagnostic.producer()).isEqualTo("jpa-hibernate");
            assertThat(diagnostic.generationId()).isEqualTo("jpa-test-generation");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/orders/BrokenEntity.java");
            assertThat(diagnostic.recommendedAction()).isEqualTo("Fix Java syntax errors or exclude this source file.");
            assertThat(diagnostic.details()).containsKey("problems");
        });
    }

    @Test
    void pluginLinkExtractorPublishesMapsToLinksFromRuntimeArtifacts(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "ORDERS")
                class OrderEntity {
                }
                """);
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ProjectProfile profile = JpaFixtureProject.profile(project);
        ExtractionContext extractionContext = new ExtractionContext(profile, query -> null);
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extractionContext);
        LinkContext linkContext = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);

        List<Link> links = plugin.linkExtractors().getFirst().extract(linkContext);

        assertThat(extractionContext.diagnostics()).isEmpty();
        assertThat(linkContext.diagnostics()).isEmpty();
        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.id()).isEqualTo("jpa.entity:com.acme.orders.OrderEntity:maps_to:db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
            assertThat(link.sourceId()).isEqualTo("jpa.entity:com.acme.orders.OrderEntity");
            assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
            assertThat(link.type()).isEqualTo("maps_to");
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.producer()).isEqualTo("jpa-hibernate");
            assertThat(link.generationId()).isEqualTo("jpa-test-generation");
            assertThat(link.fields()).containsEntry("table", "ORDERS")
                    .containsEntry("tableOriginalCase", "ORDERS")
                    .containsEntry("testScope", false);
            assertThat(link.evidence()).singleElement()
                    .satisfies(evidence -> assertThat(evidence.sourcePath())
                            .isEqualTo("src/main/java/com/acme/orders/OrderEntity.java"));
        });
    }

    @Test
    void linkExtractorIgnoresNonJpaArtifactsAndArtifactsWithoutTableFields() {
        Evidence evidence = new Evidence("java-source", "src/main/java/Foo.java", 1, 1,
                "Java class Foo", "Java class", Confidence.EXACT);
        Artifact javaArtifact = new Artifact("java.class:com.acme.Foo", "java.class", "root", "Foo",
                "com.acme.Foo", "Java class Foo", "Foo", "src/main/java/Foo.java", Map.of(),
                "java-source", "generation", List.of(evidence));
        Artifact jpaWithoutTable = new Artifact("jpa.entity:com.acme.Foo", "jpa.entity", "root", "Foo",
                "com.acme.Foo", "JPA entity Foo", "Foo", "src/main/java/Foo.java", Map.of(),
                "jpa-hibernate", "generation", List.of(new Evidence("jpa-hibernate", "src/main/java/Foo.java",
                1, 1, "@Entity Foo", "Direct JPA entity annotation", Confidence.EXACT)));
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "generation");
        LinkContext context = new LinkContext(profile, query -> null, List.of(javaArtifact, jpaWithoutTable),
                LinkExtractionScope.PROJECT_WIDE);

        List<Link> links = new JpaEntityToTableLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void hibernateXmlExtractorRemainsAvailableAsSecondPluginArtifactExtractor(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/Order.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.orders.XmlOrderEntity" table="XML_ORDERS"/>
                </hibernate-mapping>
                """);
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();

        List<Artifact> artifacts = plugin.artifactExtractors().get(1)
                .extract(project, new ExtractionContext(JpaFixtureProject.profile(project), query -> null));

        // Feature 102: the HBM extractor still emits its jpa.entity; the plugin additionally
        // materializes a db.table for the table= mapping.
        assertThat(artifacts).filteredOn(artifact -> "jpa.entity".equals(artifact.kind())).singleElement()
                .satisfies(artifact -> {
                    assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.orders.XmlOrderEntity");
                    assertThat(artifact.fields()).containsEntry("table", "XML_ORDERS");
                    assertThat(artifact.producer()).isEqualTo("jpa-hibernate");
                });
        assertThat(artifacts).filteredOn(artifact -> "db.table".equals(artifact.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:XML_ORDERS");
                    assertThat(table.fields()).containsEntry("tableProvenance", "mapping");
                    assertThat(table.producer()).isEqualTo("jpa-hibernate");
                });
    }

    @Test
    void pluginRootsApplyToBothJpaAndHibernateRuntimeExtractors(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "custom/entities", "com/acme/orders", "AnnotatedOrder.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "ANNOTATED_ORDERS")
                class AnnotatedOrder {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "DefaultOrder.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "DEFAULT_ORDERS")
                class DefaultOrder {
                }
                """);
        JpaFixtureProject.writeHibernateMapping(project, "custom/hbm/XmlOrder.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.orders.XmlOrder" table="XML_ORDERS"/>
                </hibernate-mapping>
                """);
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/DefaultOrder.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.orders.DefaultXmlOrder" table="DEFAULT_XML_ORDERS"/>
                </hibernate-mapping>
                """);
        ProjectProfile profile = new ProjectProfile("jpa-runtime-plugin-roots", project, List.of(), List.of(),
                Map.of("jpa-hibernate", Map.of("roots", List.of("custom/entities", "custom/hbm"))),
                List.of(), Map.of(
                        "java", List.of("src/main/java"),
                        "resource.main", List.of("src/main/resources")),
                "jpa-runtime-plugin-roots-generation");
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ExtractionContext javaContext = new ExtractionContext(profile, query -> null);
        ExtractionContext hbmContext = new ExtractionContext(profile, query -> null);

        List<Artifact> annotated = plugin.artifactExtractors().getFirst().extract(project, javaContext);
        List<Artifact> hbm = plugin.artifactExtractors().get(1).extract(project, hbmContext);

        // Feature 122: the jakarta-annotated entity decides its band (no diagnostic); the HBM entity
        // has no persistence namespace → one framework_version_unknown INFO.
        assertThat(javaContext.diagnostics()).isEmpty();
        assertThat(hbmContext.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly("jpa-hibernate.framework_version_unknown");
        assertThat(annotated).filteredOn(artifact -> "jpa.entity".equals(artifact.kind()))
                .extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.orders.AnnotatedOrder");
        assertThat(hbm).filteredOn(artifact -> "jpa.entity".equals(artifact.kind()))
                .extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.orders.XmlOrder");
    }

    @Test
    void descriptorDeclaresEnterpriseFriendlyOptionalSqlIntegrationWithoutRuntimeDependency() {
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();

        assertThat(plugin.descriptor().required()).singleElement().satisfies(dependency -> {
            assertThat(dependency.type()).isEqualTo("PLUGIN");
            assertThat(dependency.id()).isEqualTo("java-source");
            assertThat(dependency.versionRange()).isEqualTo("[0.1.0,1.0.0)");
            assertThat(dependency.optional()).isFalse();
        });
        assertThat(plugin.descriptor().optional()).singleElement().satisfies(dependency -> {
            assertThat(dependency.type()).isEqualTo("CAPABILITY");
            assertThat(dependency.id()).isEqualTo("sql.schema-model");
            assertThat(dependency.optional()).isTrue();
            assertThat(dependency.degradeBehavior()).isEqualTo("Skip schema-qualified table validation");
        });
        assertThat(plugin.descriptor().tools()).isEmpty();
    }

    @Test
    void diagnosticsUseStableDetailsForSchemaDeferral(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity
                @Table(schema = "SALES", catalog = "ERP", name = "ORDERS")
                class OrderEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).singleElement().satisfies(artifact -> assertThat(artifact.fields())
                .containsEntry("tableId", "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS")
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schema", "SALES")
                .containsEntry("catalog", "ERP"));
    }

    @Test
    void diagnosticsUseStableDetailsForUnsupportedEntityShape(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderPort.java", """
                package com.acme.orders;

                import jakarta.persistence.Entity;

                @Entity
                interface OrderPort {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED);
            assertThat(diagnostic.recommendedAction()).isEqualTo("Move @Entity to a Java class declaration or wait for explicit support.");
            assertThat(diagnostic.details()).containsEntry("annotationName", "Entity")
                    .containsEntry("declarationKind", "interface")
                    .containsEntry("declarationName", "OrderPort");
        });
    }

    @Test
    void unverifiedAnnotationDiagnosticDoesNotClaimArtifactImpact(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                @Entity
                class OrderEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED);
            assertThat(diagnostic.affectedArtifactIds()).isEmpty();
            assertThat(diagnostic.details()).containsEntry("annotationName", "Entity");
            assertThat(diagnostic.recommendedAction()).isEqualTo("Use a fully qualified Javax/Jakarta annotation or supported JPA import.");
        });
    }
}
