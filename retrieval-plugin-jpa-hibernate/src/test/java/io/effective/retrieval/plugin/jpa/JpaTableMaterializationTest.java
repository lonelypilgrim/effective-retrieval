package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 102: materialization of {@code db.table} artifacts from JPA/Hibernate mappings (US1) and the
 * link-time cross-qualifier divergence detector (US2). The plugin emits {@code db.table} at its
 * boundary, so these exercise {@code plugin.artifactExtractors()} and {@code JpaEntityToTableLinkExtractor}.
 */
class JpaTableMaterializationTest {

    private static final String GENERATION = "jpa-test-generation";

    private List<Artifact> extractAnnotation(Path project) throws IOException {
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        return plugin.artifactExtractors().get(0).extract(project, context);
    }

    private List<Artifact> extractHbm(Path project) throws IOException {
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        return plugin.artifactExtractors().get(1).extract(project, context);
    }

    private Artifact onlyTable(List<Artifact> artifacts) {
        List<Artifact> tables = artifacts.stream().filter(a -> "db.table".equals(a.kind())).toList();
        assertThat(tables).hasSize(1);
        return tables.get(0);
    }

    @Test
    void explicitTableAnnotationMaterializesExactDbTable(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "PatientIdentifier.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "patient_identifier")
                public class PatientIdentifier {
                }
                """);

        Artifact table = onlyTable(extractAnnotation(project));

        assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PATIENT_IDENTIFIER");
        assertThat(table.kind()).isEqualTo("db.table");
        assertThat(table.name()).isEqualTo("patient_identifier");
        assertThat(table.producer()).isEqualTo("jpa-hibernate");
        assertThat(table.fields()).containsEntry("tableProvenance", "mapping");
        assertThat(table.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/PatientIdentifier.java");
            assertThat(evidence.lineStart()).isNotNull();
        });
    }

    @Test
    void entityWithoutTableAnnotationMaterializesInferredDbTable(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "Account.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                @Entity
                public class Account {
                }
                """);

        Artifact table = onlyTable(extractAnnotation(project));

        assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
        assertThat(table.fields()).containsEntry("tableProvenance", "mapping");
        assertThat(table.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED));
    }

    @Test
    void unquotedCaseVariantsConvergeToOneDbTable(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "Lower.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "patient_identifier")
                public class Lower {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "Upper.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "PATIENT_IDENTIFIER")
                public class Upper {
                }
                """);

        List<Artifact> artifacts = extractAnnotation(project);

        // Two entities, but the two unquoted case variants normalize to one identity → one db.table.
        assertThat(artifacts).filteredOn(a -> "jpa.entity".equals(a.kind())).hasSize(2);
        assertThat(onlyTable(artifacts).id())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PATIENT_IDENTIFIER");
    }

    @Test
    void hbmExplicitTableMaterializesDbTableWithHbmEvidence(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/GlobalProperty.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.GlobalProperty" table="global_property"/>
                </hibernate-mapping>
                """);

        Artifact table = onlyTable(extractHbm(project));

        assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:GLOBAL_PROPERTY");
        assertThat(table.kind()).isEqualTo("db.table");
        assertThat(table.fields()).containsEntry("tableProvenance", "mapping");
        assertThat(table.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("jpa-hibernate");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/GlobalProperty.hbm.xml");
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
    }

    @Test
    void quotingIsCaseSensitiveSoAQuotedNameIsADistinctIdentityFromUnquoted(@TempDir Path project)
            throws IOException {
        // Quoting forces case-sensitivity: an unquoted name folds to upper-case (id "u:NAME") while a
        // quoted name keeps its kind+original (id "q:..."). So quoted vs unquoted never converge — each
        // yields its own db.table identity. This is the canonical-identity boundary the feature relies on.
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "Bare.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "patient_identifier")
                public class Bare {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "QuotedUpper.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "\\"PATIENT_IDENTIFIER\\"")
                public class QuotedUpper {
                }
                """);
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "QuotedLower.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "\\"patient_identifier\\"")
                public class QuotedLower {
                }
                """);

        List<Artifact> artifacts = extractAnnotation(project);

        assertThat(artifacts).filteredOn(a -> "jpa.entity".equals(a.kind())).hasSize(3);
        assertThat(artifacts).filteredOn(a -> "db.table".equals(a.kind())).extracting(Artifact::id)
                .containsExactlyInAnyOrder(
                        "db.table:catalog=@missing;schema=@missing;table=u:PATIENT_IDENTIFIER",
                        "db.table:catalog=@missing;schema=@missing;table=q:PATIENT_IDENTIFIER",
                        "db.table:catalog=@missing;schema=@missing;table=q:patient_identifier");
    }

    @Test
    void materializedTableCarriesLegacyBareNameHandleForFeature017Resolution(@TempDir Path project)
            throws IOException {
        JpaFixtureProject.writeJava(project, "src/main/java", "com/acme", "PatientIdentifier.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "patient_identifier")
                public class PatientIdentifier {
                }
                """);

        Artifact table = onlyTable(extractAnnotation(project));

        // Feature 017 legacy bare-name resolution keys off the normalized legacyId field; it is the
        // canonical bare-name handle (case-folded for unquoted names) that a legacy lookup resolves to.
        assertThat(table.fields()).containsEntry("legacyId", "db.table:PATIENT_IDENTIFIER");
    }

    @Test
    void hbmClassWithoutTableAttributeMaterializesNoDbTableAndKeepsItsDiagnostic(@TempDir Path project)
            throws IOException {
        // FR-005 / out-of-v1-scope: an HBM <class> with no table= keeps its existing
        // missing-required-attribute diagnostic and produces NO entity and NO db.table (no entity-name
        // fallback is added). Asserting zero db.table guards against accidentally widening v1 scope.
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/NoTable.hbm.xml", """
                <hibernate-mapping>
                    <class name="com.acme.NoTableEntity"/>
                </hibernate-mapping>
                """);
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);

        List<Artifact> artifacts = plugin.artifactExtractors().get(1).extract(project, context);

        assertThat(artifacts).filteredOn(a -> "db.table".equals(a.kind())).isEmpty();
        assertThat(context.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .contains(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE);
    }

    // ---- US2: cross-qualifier divergence detector (link phase, pre-dedup grouping) ----

    private Artifact tableArtifact(DatabaseTableIdentity identity, String source) {
        return JpaTableArtifactFactory.tableArtifact(identity, Confidence.EXACT, source, 1, 1, GENERATION);
    }

    private LinkContext linkContext(Path project, List<Artifact> artifacts) {
        return new LinkContext(JpaFixtureProject.profile(project), query -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
    }

    @Test
    void crossQualifierDivergenceEmitsBoundedDiagnosticNamingBothIds(@TempDir Path project) {
        Artifact unqualified = tableArtifact(
                DatabaseTableIdentity.unqualified("patient_identifier", "jpa.table"), "Entity.java");
        Artifact qualified = tableArtifact(
                DatabaseTableIdentity.qualified(null, "openmrs", "patient_identifier", "sql.ddl"), "schema.sql");
        LinkContext context = linkContext(project, List.of(unqualified, qualified));

        List<Link> links = new JpaEntityToTableLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE);
            assertThat(diagnostic.details()).containsEntry("bareTable", "PATIENT_IDENTIFIER");
            // ids are sorted; "schema=@missing" sorts before "schema=u:OPENMRS".
            assertThat(diagnostic.details().get("divergingTableIds"))
                    .isEqualTo(List.of(unqualified.id(), qualified.id()));
        });
    }

    @Test
    void sameIdentityDuplicatesDoNotProduceFalseDivergence(@TempDir Path project) {
        // Unqualified SQL + unqualified JPA for the same bare name share one canonical id → not a divergence.
        Artifact jpa = tableArtifact(DatabaseTableIdentity.unqualified("patient_identifier", "jpa.table"), "Entity.java");
        Artifact sql = tableArtifact(DatabaseTableIdentity.unqualified("patient_identifier", "sql.ddl"), "schema.sql");
        assertThat(jpa.id()).isEqualTo(sql.id());

        LinkContext context = linkContext(project, List.of(jpa, sql));
        new JpaEntityToTableLinkExtractor().extract(context);

        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void divergenceDiagnosticIsBoundedToSampleLimit(@TempDir Path project) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            String bare = "table_" + i;
            artifacts.add(tableArtifact(DatabaseTableIdentity.unqualified(bare, "jpa.table"), "Entity.java"));
            artifacts.add(tableArtifact(DatabaseTableIdentity.qualified(null, "openmrs", bare, "sql.ddl"), "schema.sql"));
        }
        LinkContext context = linkContext(project, artifacts);

        new JpaEntityToTableLinkExtractor().extract(context);

        long emitted = context.diagnostics().stream()
                .filter(d -> JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE.equals(d.code()))
                .count();
        assertThat(emitted).isEqualTo(20L);
        assertThat(context.diagnosticSummaries()).isNotEmpty();
    }
}
