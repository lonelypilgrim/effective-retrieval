package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T038 [US1]: db.table negative (FR-009, D12).
 *
 * <p>A materialized {@code db.table} artifact carries NONE of {@code versionBand}/
 * {@code versionConfidence}/{@code frameworkDecisionId}: the namespace band is exposed only on
 * {@code jpa.entity} and its {@code maps_to} link, never on the table (its producer is not
 * guaranteed to be the entity).
 */
class DbTableNoVersionFieldsTest {

    @Test
    void materializedDbTableHasNoVersionFields(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "Patient.java", """
                package com.acme;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "patient")
                public class Patient {
                }
                """);

        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        context.setFrameworkSelectionStore(store);

        List<Artifact> artifacts = new JpaHibernateRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, context);

        Artifact table = artifacts.stream().filter(a -> "db.table".equals(a.kind())).findFirst().orElseThrow();
        assertThat(table.fields()).doesNotContainKeys("versionBand", "versionConfidence", "frameworkDecisionId");

        Artifact entity = artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).findFirst().orElseThrow();
        assertThat(entity.fields()).containsKeys("versionBand", "versionConfidence", "frameworkDecisionId");
    }
}
