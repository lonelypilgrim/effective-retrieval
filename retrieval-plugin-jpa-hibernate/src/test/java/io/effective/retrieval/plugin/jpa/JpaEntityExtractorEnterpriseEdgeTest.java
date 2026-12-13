package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaEntityExtractorEnterpriseEdgeTest {
    @Test
    void wildcardJavaxImportExtractsEntityTableIdAndPrimaryKey(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "legacy/src", "com/acme/sales", "SalesOrder.java", """
                package com.acme.sales;

                import javax.persistence.*;

                @Entity
                @Table(name = "SALES_ORDER")
                class SalesOrder {
                    @Id
                    String id;
                }
                """);
        ProjectProfile profile = profile(project, Map.of("java", List.of("legacy/src")));

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.sales.SalesOrder");
        assertThat(artifact.fields()).containsEntry("sourceRoot", "legacy/src")
                .containsEntry("table", "SALES_ORDER")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:SALES_ORDER")
                .containsEntry("tableConfidence", "EXACT")
                .containsEntry("annotationType", "javax.persistence.Entity");
        assertThat(artifact.fields().get("columns")).asList().containsExactly(Map.of(
                "fieldName", "id",
                "fieldType", "String",
                "primaryKey", true,
                "evidencePath", "legacy/src/com/acme/sales/SalesOrder.java",
                "lineStart", 8,
                "lineEnd", 9
        ));
    }

    @Test
    void pluginRootsOverrideConfiguredJavaSourceRoots(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "custom/entities", "com/acme/custom", "CustomEntity.java", """
                package com.acme.custom;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "CUSTOM_ENTITY")
                class CustomEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/defaults", "DefaultEntity.java", """
                package com.acme.defaults;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "DEFAULT_ENTITY")
                class DefaultEntity {
                }
                """);
        ProjectProfile profile = new ProjectProfile("jpa-plugin-roots", project, List.of(), List.of(),
                Map.of("jpa-hibernate", Map.of("roots", List.of("custom/entities"))),
                List.of(), Map.of("java", List.of("src/main/java")), "jpa-plugin-roots-generation");

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.custom.CustomEntity");
        Artifact artifact = result.artifacts().getFirst();
        assertThat(artifact.fields()).containsEntry("sourceRoot", "custom/entities")
                .containsEntry("table", "CUSTOM_ENTITY");
        assertThat(artifact.evidence().getFirst().sourcePath())
                .isEqualTo("custom/entities/com/acme/custom/CustomEntity.java");
    }

    @Test
    void allMissingPluginRootsScanNothingAndReportNoRootsMatch(@TempDir Path project) throws IOException {
        // A valid-but-missing override must NOT fall back to configured java roots: the entity below
        // would be extracted by the legacy path and must stay invisible under the override.
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/defaults", "DefaultEntity.java", """
                package com.acme.defaults;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "DEFAULT_ENTITY")
                class DefaultEntity {
                }
                """);
        ProjectProfile profile = new ProjectProfile("jpa-missing-roots", project, List.of(), List.of(),
                Map.of("jpa-hibernate", Map.of("roots", List.of("missing/entities"))),
                List.of(), Map.of("java", List.of("src/main/java")), "jpa-missing-roots-generation");

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics())
                .filteredOn(d -> "jpa-hibernate.no_roots_match".equals(d.code()))
                .hasSize(1);
    }

    @Test
    void wildcardJakartaImportExtractsMultipleTopLevelEntitiesIndependently(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "Entities.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "ORDERS")
                class OrderEntity {
                }

                @Entity
                @Table(name = "CUSTOMERS")
                class CustomerEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly(
                        "jpa.entity:com.acme.sales.CustomerEntity",
                        "jpa.entity:com.acme.sales.OrderEntity"
                );
        assertThat(artifact(result, "jpa.entity:com.acme.sales.OrderEntity").fields())
                .containsEntry("table", "ORDERS")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
        assertThat(artifact(result, "jpa.entity:com.acme.sales.CustomerEntity").fields())
                .containsEntry("table", "CUSTOMERS")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMERS");
    }

    @Test
    void nestedEntityUsesNestedQualifiedNameAndSeparateTableMetadata(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "Aggregate.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                class Aggregate {
                    @Entity
                    @Table(name = "NESTED_ORDER")
                    static class NestedOrder {
                    }
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.sales.Aggregate.NestedOrder");
        assertThat(artifact.name()).isEqualTo("NestedOrder");
        assertThat(artifact.qualifiedName()).isEqualTo("com.acme.sales.Aggregate.NestedOrder");
        assertThat(artifact.fields()).containsEntry("table", "NESTED_ORDER")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:NESTED_ORDER");
        assertThat(artifact.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.lineStart()).isEqualTo(6));
    }

    @Test
    void noPackageEntityUsesSimpleQualifiedNameAndRelativeEvidence(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "", "NoPackageEntity.java", """
                import jakarta.persistence.Entity;

                @Entity
                class NoPackageEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.id()).isEqualTo("jpa.entity:NoPackageEntity");
        assertThat(artifact.qualifiedName()).isEqualTo("NoPackageEntity");
        assertThat(artifact.sourceLocation()).isEqualTo("src/main/java/NoPackageEntity.java");
        assertThat(artifact.evidence().getFirst().sourcePath()).isEqualTo("src/main/java/NoPackageEntity.java");
    }

    @Test
    void abstractEntityIsSupportedAndPreservesOriginalCase(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "AbstractLedgerEntry.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "LedgerEntry")
                abstract class AbstractLedgerEntry {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.sales.AbstractLedgerEntry");
        assertThat(artifact.fields()).containsEntry("table", "LedgerEntry")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:LEDGERENTRY")
                .containsEntry("tableConfidence", "EXACT");
        assertThat(new JpaEntityExtractor().links(result.artifacts()).getFirst().targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:LEDGERENTRY");
    }

    @Test
    void blankTableNameUsesEntityNameAndEntityEvidence(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "AuditEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity(name = "AuditRecord")
                @Table(name = "   ")
                class AuditEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.fields()).containsEntry("entityName", "AuditRecord")
                .containsEntry("table", "AuditRecord")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(new JpaEntityExtractor().links(result.artifacts()).getFirst().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(artifact.evidence().getFirst().snippet()).isEqualTo("@Entity com.acme.sales.AuditEntity");
    }

    @Test
    void singleMemberEntityValueDrivesDefaultTableName(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "AuditEntity.java", """
                package com.acme.sales;

                import javax.persistence.Entity;

                @Entity("AuditTrail")
                class AuditEntity {
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields()).containsEntry("entityName", "AuditTrail")
                .containsEntry("table", "AuditTrail")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:AUDITTRAIL")
                .containsEntry("tableConfidence", "INFERRED");
    }

    @Test
    void tableWithoutNameButWithSchemaPreservesMetadataAndDeferredDiagnostic(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "SchemaOnlyEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                @Table(schema = "SALES")
                class SchemaOnlyEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.fields()).containsEntry("table", "SchemaOnlyEntity")
                .containsEntry("schema", "SALES")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=u:SALES;table=u:SCHEMAONLYENTITY")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void catalogOnlyTablePreservesCatalogWithoutChangingTargetId(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "CatalogEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                @Table(catalog = "ERP", name = "ORDERS")
                class CatalogEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        JpaAnnotationExtractionResult result = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);
        Link link = extractor.links(result.artifacts()).getFirst();

        assertThat(artifact.fields()).containsEntry("catalog", "ERP")
                .containsEntry("table", "ORDERS")
                .containsEntry("tableId", "db.table:catalog=u:ERP;schema=@missing;table=u:ORDERS");
        assertThat(link.targetId()).isEqualTo("db.table:catalog=u:ERP;schema=@missing;table=u:ORDERS");
        assertThat(link.fields()).containsEntry("catalog", "ERP")
                .doesNotContainEntry("schema", "SALES");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void unsupportedNonLiteralTableNameFallsBackToInferredMappingWithoutCrash(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "DynamicTableEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                @Table(name = TABLE_NAME)
                class DynamicTableEntity {
                    static final String TABLE_NAME = "DYNAMIC_ORDERS";
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        Artifact artifact = onlyArtifact(result);
        assertThat(artifact.fields()).containsEntry("table", "DynamicTableEntity")
                .containsEntry("tableConfidence", "INFERRED")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:DYNAMICTABLEENTITY");
        assertThat(new JpaEntityExtractor().links(result.artifacts()).getFirst().targetId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:DYNAMICTABLEENTITY");
    }

    @Test
    void configuredMissingSourceRootEmitsDiagnosticAndProcessesExistingRoot(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                }
                """);
        ProjectProfile profile = profile(project, Map.of("java", List.of("missing/src", "src/main/java")));

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.sales.OrderEntity");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("path", "missing/src")
                .containsEntry("rootKind", "java.source")
                .containsEntry("configuredKey", "java")
                .containsEntry("legacyCode", "jpa.source_root_missing");
    }

    @Test
    void defaultExtractionUsesFallbackRootsAndReportsFallbackDiagnostic(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.sales.OrderEntity");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("paths", List.of("src/main/java", "src/test/java"))
                .containsEntry("rootKinds", List.of("java.source", "java.test"))
                .containsEntry("configuredKeys", List.of("java", "tests"))
                .containsEntry("legacyCode", "jpa.source_root_fallback");
    }

    @Test
    void standardJavaRootKindsControlScopeWithoutFallbackDiagnostics(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "custom/main", "com/acme/sales", "MainEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class MainEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "custom/test", "com/acme/sales", "TestEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class TestEntity {
                }
                """);
        ProjectProfile profile = profile(project, Map.of(
                "java.source", List.of("custom/main"),
                "java.test", List.of("custom/test")));

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.sales.MainEntity", "jpa.entity:com.acme.sales.TestEntity");
        assertThat(result.artifacts().getFirst().fields())
                .containsEntry("sourceRoot", "custom/main")
                .containsEntry("testScope", false);
        assertThat(result.artifacts().get(1).fields())
                .containsEntry("sourceRoot", "custom/test")
                .containsEntry("testScope", true);
    }

    @Test
    void generatedTargetSourcesAreSkipped(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "target/generated-sources", "com/acme/sales", "GeneratedEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class GeneratedEntity {
                }
                """);
        ProjectProfile profile = profile(project, Map.of("java", List.of("src/main/java", "target/generated-sources")));

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.sales.OrderEntity");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void commentsInAnnotatedEntityDoNotEnterSearchableText(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                    // SECRET_INTERNAL_QUERY_SHOULD_NOT_BE_SEARCHABLE
                    String visibleFieldName;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.searchableText()).contains("OrderEntity")
                .doesNotContain("SECRET_INTERNAL_QUERY_SHOULD_NOT_BE_SEARCHABLE");
    }

    @Test
    void fieldsWithoutColumnRemainOutOfExactColumnMetadata(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                    String description;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields()).doesNotContainKey("columns");
        assertThat(artifact.searchableText()).contains("OrderEntity")
                .doesNotContain("description");
    }

    @Test
    void idOnlyFieldCreatesPrimaryKeyMetadataWithoutColumnName(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                class OrderEntity {
                    @Id
                    Long id;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields().get("columns")).asList().containsExactly(Map.of(
                "fieldName", "id",
                "fieldType", "Long",
                "primaryKey", true,
                "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                "lineStart", 7,
                "lineEnd", 8
        ));
    }

    @Test
    void columnWithoutIdCreatesNonPrimaryColumnMetadata(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                class OrderEntity {
                    @Column(name = "STATUS")
                    String status;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields().get("columns")).asList().containsExactly(Map.of(
                "fieldName", "status",
                "fieldType", "String",
                "primaryKey", false,
                "columnName", "STATUS",
                "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                "lineStart", 7,
                "lineEnd", 7
        ));
    }

    @Test
    void multipleVariablesInOneFieldDeclarationEachGetColumnMetadata(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                class OrderEntity {
                    @Column(name = "AMOUNT")
                    int subtotal, total;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields().get("columns")).asList().containsExactly(
                Map.of(
                        "fieldName", "subtotal",
                        "fieldType", "int",
                        "primaryKey", false,
                        "columnName", "AMOUNT",
                        "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                        "lineStart", 7,
                        "lineEnd", 7
                ),
                Map.of(
                        "fieldName", "total",
                        "fieldType", "int",
                        "primaryKey", false,
                        "columnName", "AMOUNT",
                        "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                        "lineStart", 7,
                        "lineEnd", 7
                )
        );
    }

    @Test
    void arrayRelationshipIsMarkedCollectionLike(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                class OrderEntity {
                    @OneToMany
                    OrderLineEntity[] lines;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields().get("relationships")).asList().containsExactly(Map.of(
                "annotationType", "jakarta.persistence.OneToMany",
                "fieldName", "lines",
                "fieldType", "OrderLineEntity[]",
                "collectionLike", true,
                "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                "lineStart", 7,
                "lineEnd", 7
        ));
    }

    @Test
    void manyToManySetRelationshipRecordsMappedByAndDoesNotCreateRelationshipLink(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;
                import java.util.Set;

                @Entity
                class OrderEntity {
                    @ManyToMany(mappedBy = "orders")
                    Set<TagEntity> tags;
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        JpaAnnotationExtractionResult result = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(artifact.fields().get("relationships")).asList().containsExactly(Map.of(
                "annotationType", "jakarta.persistence.ManyToMany",
                "fieldName", "tags",
                "fieldType", "Set<TagEntity>",
                "mappedBy", "orders",
                "collectionLike", true,
                "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                "lineStart", 8,
                "lineEnd", 8
        ));
        assertThat(extractor.links(result.artifacts())).extracting(Link::type).containsExactly("maps_to");
    }

    @Test
    void fullyQualifiedRelationshipAnnotationIsCaptured(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                    @javax.persistence.OneToOne(targetEntity = CustomerEntity.class)
                    CustomerEntity customer;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields().get("relationships")).asList().containsExactly(Map.of(
                "annotationType", "javax.persistence.OneToOne",
                "fieldName", "customer",
                "fieldType", "CustomerEntity",
                "targetEntity", "CustomerEntity.class",
                "collectionLike", false,
                "evidencePath", "src/main/java/com/acme/sales/OrderEntity.java",
                "lineStart", 7,
                "lineEnd", 7
        ));
    }

    @Test
    void nonJpaRelationshipSimpleNameIsIgnored(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OrderEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                    @ManyToOne
                    CustomerEntity customer;
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(artifact.fields()).doesNotContainKey("relationships");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED);
    }

    @Test
    void linkCopiesTestScopeFromTestEntity(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/test/java", "com/acme/sales", "TestEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "TEST_ORDERS")
                class TestEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        JpaAnnotationExtractionResult result = extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project));
        Link link = extractor.links(result.artifacts()).getFirst();

        assertThat(result.artifacts().getFirst().fields()).containsEntry("testScope", true);
        assertThat(link.fields()).containsEntry("testScope", true)
                .containsEntry("table", "TEST_ORDERS");
        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:TEST_ORDERS");
    }

    @Test
    void noJavaFilesProducesNoArtifactsAndNoDiagnosticsWithConfiguredExistingRoot(@TempDir Path project) throws IOException {
        Files.createDirectories(project.resolve("src/main/java"));

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void javaFilesWithoutJpaAnnotationsProduceNoArtifactsAndNoDiagnostics(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "PlainType.java", """
                package com.acme.sales;

                class PlainType {
                    String name;
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void importDeclarationAloneDoesNotCreateArtifact(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "OnlyImport.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                class OnlyImport {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void hibernateXmlExtractorStillReadsClassNameAndTable(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/com/acme/Order.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.sales.XmlOrderEntity" table="XML_ORDERS">
                        <id name="id"/>
                    </class>
                </hibernate-mapping>
                """);

        List<Artifact> artifacts = new HibernateMappingArtifactExtractor().extract(project);

        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.sales.XmlOrderEntity");
            assertThat(artifact.name()).isEqualTo("XmlOrderEntity");
            assertThat(artifact.fields()).containsEntry("table", "XML_ORDERS");
            assertThat(artifact.producer()).isEqualTo("jpa-hibernate");
            assertThat(artifact.evidence().getFirst().sourcePath())
                    .isEqualTo("src/main/resources/com/acme/Order.hbm.xml");
        });
    }

    @Test
    void legacyCommentMarkerNoLongerCreatesJpaArtifact(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/sales", "CommentEntity.java", """
                package com.acme.sales;

                // entity table=ORDERS
                class CommentEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(new JpaEntityExtractor().extract(project)).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void sourceRootsFromProfileControlTestScopeInsteadOfJUnitAnnotations(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "custom/tests", "com/acme/sales", "ProfileTestEntity.java", """
                package com.acme.sales;

                import jakarta.persistence.Entity;

                @Entity
                class ProfileTestEntity {
                }
                """);
        ProjectProfile profile = profile(project, Map.of("tests", List.of("custom/tests")));

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project, profile));

        assertThat(artifact.fields()).containsEntry("sourceRoot", "custom/tests")
                .containsEntry("testScope", true);
    }

    private Artifact onlyArtifact(JpaAnnotationExtractionResult result) {
        assertThat(result.artifacts()).hasSize(1);
        return result.artifacts().getFirst();
    }

    private Artifact artifact(JpaAnnotationExtractionResult result, String id) {
        return result.artifacts().stream().filter(artifact -> artifact.id().equals(id)).findFirst().orElseThrow();
    }

    private ProjectProfile profile(Path project, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("jpa-edge", project, List.of(), List.of(), Map.of(), List.of(), sourceRoots,
                "jpa-edge-generation");
    }
}
