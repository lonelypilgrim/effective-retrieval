package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaSearchableMetadataContractTest {
    @Test
    void searchableTextIncludesUsefulStructuralTermsButNotMethodBodyText(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/search", "SearchableEntity.java", """
                package com.acme.search;

                import jakarta.persistence.*;
                import java.util.List;

                @Entity(name = "SearchableModel")
                @Table(schema = "SEARCH", catalog = "CAT", name = "SEARCHABLE_TABLE")
                class SearchableEntity {
                    @Id
                    @Column(name = "ENTITY_ID")
                    String id;

                    @OneToMany(mappedBy = "searchable")
                    List<SearchableChild> children;

                    void calculate() {
                        String bodyOnlySecret = "SHOULD_NOT_APPEAR";
                    }
                }
                """);

        Artifact artifact = new JpaEntityExtractor().extractWithDiagnostics(project, JpaFixtureProject.profile(project))
                .artifacts().getFirst();

        assertThat(artifact.searchableText()).contains(
                "jpa.entity:com.acme.search.SearchableEntity",
                "SearchableEntity",
                "com.acme.search.SearchableEntity",
                "SearchableModel",
                "SEARCHABLE_TABLE",
                "SEARCH",
                "CAT",
                "id",
                "ENTITY_ID",
                "children",
                "SearchableChild",
                "OneToMany"
        );
        assertThat(artifact.searchableText()).doesNotContain("bodyOnlySecret", "SHOULD_NOT_APPEAR");
    }

    @Test
    void searchableTextForMinimalEntityAvoidsBroadSourceDump(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/search", "MinimalEntity.java", """
                package com.acme.search;

                import jakarta.persistence.Entity;

                @Entity
                class MinimalEntity {
                    String sourceOnlyImplementationDetail;
                }
                """);

        Artifact artifact = new JpaEntityExtractor().extractWithDiagnostics(project, JpaFixtureProject.profile(project))
                .artifacts().getFirst();

        assertThat(artifact.searchableText()).contains(
                "jpa.entity:com.acme.search.MinimalEntity",
                "MinimalEntity",
                "com.acme.search.MinimalEntity",
                "jakarta.persistence.Entity"
        );
        assertThat(artifact.searchableText()).doesNotContain("sourceOnlyImplementationDetail");
        assertThat(artifact.fields()).doesNotContainKeys("columns", "relationships", "schema", "catalog");
    }

    @Test
    void linkEvidenceTracksExplicitTableAnnotationLine(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/search", "OrderEntity.java", """
                package com.acme.search;

                import jakarta.persistence.*;

                @Entity
                @Table(name = "ORDERS")
                class OrderEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        Link link = extractor.links(extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project)).artifacts())
                .getFirst();

        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/search/OrderEntity.java");
            assertThat(evidence.lineStart()).isEqualTo(5);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.snippet()).isEqualTo("@Entity com.acme.search.OrderEntity");
            assertThat(evidence.reason()).isEqualTo("Direct JPA entity annotation");
        });
    }

    @Test
    void inferredLinkEvidenceTracksEntityAnnotationLine(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/search", "InferredEntity.java", """
                package com.acme.search;

                import jakarta.persistence.Entity;

                @Entity(name = "InferredModel")
                class InferredEntity {
                }
                """);
        JpaEntityExtractor extractor = new JpaEntityExtractor();

        Link link = extractor.links(extractor.extractWithDiagnostics(project, JpaFixtureProject.profile(project)).artifacts())
                .getFirst();

        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:INFERREDMODEL");
        assertThat(link.reason()).isEqualTo("Inferred JPA table mapping from entity name");
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.lineStart()).isEqualTo(5);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.snippet()).isEqualTo("@Entity com.acme.search.InferredEntity");
        });
    }

    @Test
    void artifactDocumentContainsOnlyStableSearchFields(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme/search", "DocumentEntity.java", """
                package com.acme.search;

                import jakarta.persistence.Entity;

                @Entity
                class DocumentEntity {
                }
                """);

        Artifact artifact = new JpaEntityExtractor().extractWithDiagnostics(project, JpaFixtureProject.profile(project))
                .artifacts().getFirst();

        assertThat(artifact.searchableDocument()).containsEntry("id", "jpa.entity:com.acme.search.DocumentEntity")
                .containsEntry("kind", "jpa.entity")
                .containsEntry("module", "root")
                .containsEntry("name", "DocumentEntity")
                .containsEntry("qualifiedName", "com.acme.search.DocumentEntity")
                .containsEntry("summary", "JPA entity com.acme.search.DocumentEntity");
        assertThat(artifact.searchableDocument()).containsOnlyKeys(
                "id", "kind", "module", "name", "qualifiedName", "summary", "searchableText");
    }
}
