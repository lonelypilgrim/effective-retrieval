package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaEntityExtractorTest {
    @Test
    void extractsAnnotationBackedEntitiesWithOriginalNamesAndLineEvidence(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import javax.persistence.Entity;

                @Entity(name = "OrderModel")
                public class OrderEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "InvoiceEntity.java", """
                package com.acme.orders;

                @jakarta.persistence.Entity
                class InvoiceEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly(
                        "jpa.entity:com.acme.orders.InvoiceEntity",
                        "jpa.entity:com.acme.orders.OrderEntity"
                );
        Artifact order = artifact(result.artifacts(), "jpa.entity:com.acme.orders.OrderEntity");
        assertThat(order.name()).isEqualTo("OrderEntity");
        assertThat(order.qualifiedName()).isEqualTo("com.acme.orders.OrderEntity");
        assertThat(order.sourceLocation()).isEqualTo("src/main/java/com/acme/orders/OrderEntity.java");
        assertThat(order.fields()).containsEntry("entityName", "OrderModel")
                .containsEntry("table", "OrderModel")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:ORDERMODEL")
                .containsEntry("legacyId", "db.table:ORDERMODEL")
                .containsEntry("tableConfidence", "INFERRED")
                .containsEntry("annotationType", "javax.persistence.Entity")
                .containsEntry("sourceRoot", "src/main/java")
                .containsEntry("testScope", false);
        assertThat(order.searchableText()).contains("OrderEntity", "com.acme.orders.OrderEntity", "OrderModel");
        assertThat(order.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("jpa-hibernate");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderEntity.java");
            assertThat(evidence.lineStart()).isEqualTo(5);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void ignoresCommentsStringsUnimportedSimpleNamesAndLocalAnnotations(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "FalsePositiveEntity.java", """
                package com.acme.orders;

                import com.acme.persistence.*;

                // entity table=ORDERS
                class FalsePositiveEntity {
                    String marker = "@Entity @Table(name = \\"ORDERS\\")";
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "LocalEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @interface Entity {}

                @Entity
                class LocalEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("annotationName", "Entity");
    }

    @Test
    void reportsUnsupportedEntityShapesAndMappedSuperclassGaps(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "UnsupportedShapes.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity interface EntityPort {}
                @Entity enum EntityStatus { OPEN }
                @Entity @interface EntityMarker {}
                @Entity record EntityRecord(String id) {}
                @MappedSuperclass class BaseEntity {}
                @Embeddable class Money {}
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED
                );
        assertThat(result.diagnostics()).extracting(diagnostic -> diagnostic.details().get("declarationKind"))
                .containsExactly("enum", "annotation", "record", "interface", "class", "class");
    }

    @Test
    void mapsExplicitAndInferredTablesWithCurrentDatabaseTableIds(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;

                @Entity
                @Table(schema = "SALES", catalog = "ERP", name = "OrderLine")
                class OrderEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "AuditEntity.java", """
                package com.acme.orders;

                import javax.persistence.Entity;

                @Entity("AuditRecord")
                class AuditEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        JpaAnnotationExtractionResult result = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        List<Link> links = extractor.links(result.artifacts());

        Artifact order = artifact(result.artifacts(), "jpa.entity:com.acme.orders.OrderEntity");
        assertThat(order.fields()).containsEntry("table", "OrderLine")
                .containsEntry("tableId", "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERLINE")
                .containsEntry("legacyId", "db.table:ORDERLINE")
                .containsEntry("tableConfidence", "EXACT")
                .containsEntry("schema", "SALES")
                .containsEntry("catalog", "ERP");
        Artifact audit = artifact(result.artifacts(), "jpa.entity:com.acme.orders.AuditEntity");
        assertThat(audit.fields()).containsEntry("entityName", "AuditRecord")
                .containsEntry("table", "AuditRecord")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:AUDITRECORD")
                .containsEntry("legacyId", "db.table:AUDITRECORD")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(links).extracting(Link::id)
                .containsExactly(
                        "jpa.entity:com.acme.orders.AuditEntity:maps_to:db.table:catalog=@missing;schema=@missing;table=u:AUDITRECORD",
                        "jpa.entity:com.acme.orders.OrderEntity:maps_to:db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERLINE"
                );
        Link orderLink = link(links,
                "jpa.entity:com.acme.orders.OrderEntity:maps_to:db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERLINE");
        assertThat(orderLink.targetId()).isEqualTo("db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERLINE");
        assertThat(orderLink.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(orderLink.fields()).containsEntry("table", "OrderLine")
                .containsEntry("tableOriginalCase", "OrderLine")
                .containsEntry("legacyId", "db.table:ORDERLINE")
                .containsEntry("schema", "SALES")
                .containsEntry("catalog", "ERP");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void extractsColumnAndRelationshipMetadataWithoutRelationshipLinks(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.*;
                import java.util.List;

                @Entity
                @Table(name = "ORDERS")
                class OrderEntity {
                    @Id
                    @Column(name = "ORDER_ID", nullable = false, length = 64, unique = true)
                    String id;

                    String internalNote;

                    @ManyToOne(targetEntity = CustomerEntity.class)
                    CustomerEntity customer;

                    @OneToMany(mappedBy = "order")
                    List<OrderLineEntity> lines;
                }
                """);

        JpaEntityExtractor extractor = new JpaEntityExtractor();
        JpaAnnotationExtractionResult result = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        Artifact order = artifact(result.artifacts(), "jpa.entity:com.acme.orders.OrderEntity");

        assertThat(order.fields().get("columns")).asList().containsExactly(Map.of(
                "fieldName", "id",
                "fieldType", "String",
                "primaryKey", true,
                "columnName", "ORDER_ID",
                "nullable", false,
                "length", 64,
                "unique", true,
                "evidencePath", "src/main/java/com/acme/orders/OrderEntity.java",
                "lineStart", 10,
                "lineEnd", 10
        ));
        assertThat(order.fields().get("relationships")).asList().containsExactly(
                Map.of(
                        "annotationType", "jakarta.persistence.ManyToOne",
                        "fieldName", "customer",
                        "fieldType", "CustomerEntity",
                        "targetEntity", "CustomerEntity.class",
                        "collectionLike", false,
                        "evidencePath", "src/main/java/com/acme/orders/OrderEntity.java",
                        "lineStart", 15,
                        "lineEnd", 15
                ),
                Map.of(
                        "annotationType", "jakarta.persistence.OneToMany",
                        "fieldName", "lines",
                        "fieldType", "List<OrderLineEntity>",
                        "mappedBy", "order",
                        "collectionLike", true,
                        "evidencePath", "src/main/java/com/acme/orders/OrderEntity.java",
                        "lineStart", 18,
                        "lineEnd", 18
                )
        );
        assertThat(order.searchableText()).contains("ORDER_ID", "customer", "OrderLineEntity", "ManyToOne");
        assertThat(extractor.links(result.artifacts())).extracting(Link::type).containsExactly("maps_to");
    }

    @Test
    void marksTestScopeAndContinuesAfterParseFailure(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/test/java", "com/acme/orders", "TestOrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.Entity;

                @Entity
                class TestOrderEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "BrokenEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.Entity;

                @Entity
                class BrokenEntity {
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.orders.TestOrderEntity");
        assertThat(result.artifacts().getFirst().fields()).containsEntry("testScope", true);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.PARSE_FAILED);
        assertThat(result.diagnostics().getFirst().sourceLocation())
                .isEqualTo("src/main/java/com/acme/orders/BrokenEntity.java");
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("path", "src/main/java/com/acme/orders/BrokenEntity.java")
                .containsEntry("rootKind", "java.source")
                .containsEntry("legacyCode", "jpa.parse_failed");
    }

    @Test
    void repeatedExtractionProducesDeterministicArtifactsLinksAndDiagnostics(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/orders", "OrderEntity.java", """
                package com.acme.orders;

                import jakarta.persistence.*;

                @Entity
                @Table(schema = "SALES", name = "ORDERS")
                class OrderEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        JpaAnnotationExtractionResult first = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        JpaAnnotationExtractionResult second = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));

        assertThat(first.artifacts()).isEqualTo(second.artifacts());
        assertThat(extractor.links(first.artifacts())).isEqualTo(extractor.links(second.artifacts()));
        assertThat(first.diagnostics()).isEqualTo(second.diagnostics());
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(artifact -> artifact.id().equals(id)).findFirst().orElseThrow();
    }

    private Link link(List<Link> links, String id) {
        return links.stream().filter(link -> link.id().equals(id)).findFirst().orElseThrow();
    }
}
