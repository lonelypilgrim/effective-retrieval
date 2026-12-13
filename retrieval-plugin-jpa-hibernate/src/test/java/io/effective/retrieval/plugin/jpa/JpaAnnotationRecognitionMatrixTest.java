package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaAnnotationRecognitionMatrixTest {
    @Test
    void explicitJavaxImportsRecognizeAllSupportedStructuralAnnotations(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "JavaxEntity.java", """
                package com.acme.matrix;

                import javax.persistence.Entity;
                import javax.persistence.Table;
                import javax.persistence.Id;
                import javax.persistence.Column;
                import javax.persistence.ManyToOne;

                @Entity
                @Table(name = "JAVAX_ENTITY")
                class JavaxEntity {
                    @Id
                    @Column(name = "ENTITY_ID")
                    String id;

                    @ManyToOne
                    CustomerEntity customer;
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(artifact.fields()).containsEntry("annotationType", "javax.persistence.Entity")
                .containsEntry("table", "JAVAX_ENTITY")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:JAVAX_ENTITY");
        assertThat(artifact.fields().get("columns")).asList().containsExactly(java.util.Map.of(
                "fieldName", "id",
                "fieldType", "String",
                "primaryKey", true,
                "columnName", "ENTITY_ID",
                "evidencePath", "src/main/java/com/acme/matrix/JavaxEntity.java",
                "lineStart", 13,
                "lineEnd", 13
        ));
        assertThat(artifact.fields().get("relationships")).asList().containsExactly(java.util.Map.of(
                "annotationType", "javax.persistence.ManyToOne",
                "fieldName", "customer",
                "fieldType", "CustomerEntity",
                "collectionLike", false,
                "evidencePath", "src/main/java/com/acme/matrix/JavaxEntity.java",
                "lineStart", 16,
                "lineEnd", 16
        ));
    }

    @Test
    void explicitJakartaImportsRecognizeAllSupportedStructuralAnnotations(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "JakartaEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                import jakarta.persistence.Id;
                import jakarta.persistence.Column;
                import jakarta.persistence.OneToOne;

                @Entity
                @Table(name = "JAKARTA_ENTITY")
                class JakartaEntity {
                    @Id
                    @Column(name = "ENTITY_ID")
                    String id;

                    @OneToOne
                    CustomerEntity customer;
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(artifact.fields()).containsEntry("annotationType", "jakarta.persistence.Entity")
                .containsEntry("table", "JAKARTA_ENTITY")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:JAKARTA_ENTITY");
        assertThat(artifact.fields().get("columns")).asList().containsExactly(java.util.Map.of(
                "fieldName", "id",
                "fieldType", "String",
                "primaryKey", true,
                "columnName", "ENTITY_ID",
                "evidencePath", "src/main/java/com/acme/matrix/JakartaEntity.java",
                "lineStart", 13,
                "lineEnd", 13
        ));
        assertThat(artifact.fields().get("relationships")).asList().containsExactly(java.util.Map.of(
                "annotationType", "jakarta.persistence.OneToOne",
                "fieldName", "customer",
                "fieldType", "CustomerEntity",
                "collectionLike", false,
                "evidencePath", "src/main/java/com/acme/matrix/JakartaEntity.java",
                "lineStart", 16,
                "lineEnd", 16
        ));
    }

    @Test
    void fullyQualifiedAnnotationsDoNotNeedImports(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "FullyQualifiedEntity.java", """
                package com.acme.matrix;

                @jakarta.persistence.Entity
                @javax.persistence.Table(name = "FQ_ENTITY")
                class FullyQualifiedEntity {
                    @jakarta.persistence.Id
                    @javax.persistence.Column(name = "FQ_ID")
                    String id;
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.fields()).containsEntry("annotationType", "jakarta.persistence.Entity")
                .containsEntry("table", "FQ_ENTITY")
                .containsEntry("tableId", "db.table:catalog=@missing;schema=@missing;table=u:FQ_ENTITY");
        assertThat(artifact.fields().get("columns")).asList().containsExactly(java.util.Map.of(
                "fieldName", "id",
                "fieldType", "String",
                "primaryKey", true,
                "columnName", "FQ_ID",
                "evidencePath", "src/main/java/com/acme/matrix/FullyQualifiedEntity.java",
                "lineStart", 7,
                "lineEnd", 7
        ));
    }

    @Test
    void staticJpaImportsDoNotCountAsAnnotationEvidence(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "StaticImportEntity.java", """
                package com.acme.matrix;

                import static jakarta.persistence.Entity.*;

                @Entity
                class StaticImportEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).singleElement()
                .satisfies(diagnostic -> assertThat(diagnostic.code())
                        .isEqualTo(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED));
    }

    @Test
    void unsupportedJpaPackageDoesNotCountEvenWithPersistenceLikeName(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "UnsupportedPackageEntity.java", """
                package com.acme.matrix;

                @com.vendor.persistence.Entity
                class UnsupportedPackageEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED);
            assertThat(diagnostic.details()).containsEntry("annotationName", "com.vendor.persistence.Entity");
        });
    }

    @Test
    void explicitSupportedImportWinsOverLocalTypeWithSameSimpleName(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "ExplicitImportEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.Entity;

                @interface Entity {
                }

                @Entity
                class ExplicitImportEntity {
                }
                """);

        Artifact artifact = onlyArtifact(new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project)));

        assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.matrix.ExplicitImportEntity");
        assertThat(artifact.fields()).containsEntry("annotationType", "jakarta.persistence.Entity");
    }

    @Test
    void wildcardImportIsShadowedOnlyForTheLocalAnnotationName(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "PartiallyShadowedEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.*;

                @interface Table {
                }

                @Entity
                @Table(name = "SHOULD_NOT_APPLY")
                class PartiallyShadowedEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(artifact.fields()).containsEntry("annotationType", "jakarta.persistence.Entity")
                .containsEntry("table", "PartiallyShadowedEntity")
                .containsEntry("tableConfidence", "INFERRED");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED);
    }

    @Test
    void mixedJavaxAndJakartaNamespacesInOneProjectAreBothAccepted(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/javax", "JavaxEntity.java", """
                package com.acme.javax;

                import javax.persistence.Entity;
                import javax.persistence.Table;

                @Entity
                @Table(name = "JAVAX_TABLE")
                class JavaxEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/jakarta", "JakartaEntity.java", """
                package com.acme.jakarta;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "JAKARTA_TABLE")
                class JakartaEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.jakarta.JakartaEntity", "jpa.entity:com.acme.javax.JavaxEntity");
        assertThat(artifact(result, "jpa.entity:com.acme.javax.JavaxEntity").fields())
                .containsEntry("annotationType", "javax.persistence.Entity")
                .containsEntry("table", "JAVAX_TABLE");
        assertThat(artifact(result, "jpa.entity:com.acme.jakarta.JakartaEntity").fields())
                .containsEntry("annotationType", "jakarta.persistence.Entity")
                .containsEntry("table", "JAKARTA_TABLE");
    }

    @Test
    void unverifiedColumnAndRelationshipAnnotationsDoNotCreateMetadata(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "OrderEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.Entity;

                @Entity
                class OrderEntity {
                    @Id
                    String id;

                    @OneToMany
                    java.util.List<OrderLine> lines;
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));
        Artifact artifact = onlyArtifact(result);

        assertThat(artifact.fields()).doesNotContainKeys("columns", "relationships");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED,
                        JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED
                );
    }

    @Test
    void importOrderDoesNotAffectDeterministicArtifactOrder(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "ZedEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.Table;
                import jakarta.persistence.Entity;

                @Entity
                @Table(name = "ZED")
                class ZedEntity {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/matrix", "AlphaEntity.java", """
                package com.acme.matrix;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "ALPHA")
                class AlphaEntity {
                }
                """);

        JpaAnnotationExtractionResult result = new JpaEntityExtractor().extractWithDiagnostics(project,
                JpaFixtureProject.profile(project));

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.matrix.AlphaEntity", "jpa.entity:com.acme.matrix.ZedEntity");
    }

    private Artifact onlyArtifact(JpaAnnotationExtractionResult result) {
        assertThat(result.artifacts()).hasSize(1);
        return result.artifacts().getFirst();
    }

    private Artifact artifact(JpaAnnotationExtractionResult result, String id) {
        return result.artifacts().stream().filter(artifact -> artifact.id().equals(id)).findFirst().orElseThrow();
    }
}
