package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 102 cross-plugin runtime coverage: SQL + JPA/HBM materialize {@code db.table} artifacts that
 * converge at one canonical identity (US2), entity {@code maps_to} links resolve to them (US3, no
 * dangling), and a cross-qualifier mismatch keeps both tables distinct while emitting the bounded
 * divergence diagnostic into the manifest (FR-003/FR-014).
 */
class Feature102TableMaterializationRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String PATIENT_TABLE = "db.table:catalog=@missing;schema=@missing;table=u:PATIENT_IDENTIFIER";

    private IndexingManifest index() {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new JavaSourceRetrievalPlugin(), new JpaHibernateRetrievalPlugin(),
                        new SqlSchemaRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private void writeEntity(String simpleName, String tableAnnotation) throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile(
                "src/main/java/org/acme/" + simpleName + ".java",
                "package org.acme;\n"
                        + "import jakarta.persistence.Entity;\n"
                        + "import jakarta.persistence.Table;\n"
                        + "@Entity\n" + tableAnnotation + "\n"
                        + "public class " + simpleName + " {\n}\n");
    }

    @Test
    void jpaAnnotationAndHbmMappingAtSameIdentityConvergeToOneTableWithBothEvidences() throws Exception {
        // US2 scenario 3: a JPA @Table and an HBM table= that resolve to the same identity must collapse
        // to a single db.table carrying both source evidences, via the coordinator's exact-id dedup.
        writeEntity("PatientIdentifier", "@Table(name = \"patient_identifier\")");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/Legacy.hbm.xml",
                "<hibernate-mapping>\n"
                        + "  <class name=\"org.acme.LegacyPatientIdentifier\" table=\"patient_identifier\"/>\n"
                        + "</hibernate-mapping>\n");

        index();
        GraphSnapshot snapshot = snapshot();

        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(PATIENT_TABLE);
                    // Both mapping sources contributed evidence to the one converged artifact.
                    assertThat(table.evidence()).extracting(Evidence::sourcePath)
                            .contains("src/main/java/org/acme/PatientIdentifier.java",
                                    "src/main/resources/Legacy.hbm.xml");
                });
    }

    @Test
    void sqlAndJpaConvergeToOneTableWithMergedEvidenceAndResolvedLink() throws Exception {
        writeEntity("PatientIdentifier", "@Table(name = \"patient_identifier\")");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE patient_identifier (id INT);\n");

        index();
        GraphSnapshot snapshot = snapshot();

        // US2: exactly one db.table for the shared identity, carrying both producers' evidence.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(PATIENT_TABLE);
                    assertThat(table.evidence()).extracting(Evidence::producer)
                            .containsExactlyInAnyOrder("sql-schema", "jpa-hibernate");
                });
        // US3: the entity's maps_to link resolves to the materialized table (not dropped as dangling).
        assertThat(snapshot.linksUnboundedScan()).filteredOn(link -> "maps_to".equals(link.type()))
                .singleElement().satisfies(link -> assertThat(link.targetId()).isEqualTo(PATIENT_TABLE));
    }

    @Test
    void mappingOnlyTableIsMaterializedWithMappingProvenanceAndResolvedLink() throws Exception {
        writeEntity("GlobalProperty", "@Table(name = \"global_property\")");

        index();
        GraphSnapshot snapshot = snapshot();

        String tableId = "db.table:catalog=@missing;schema=@missing;table=u:GLOBAL_PROPERTY";
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(tableId);
                    assertThat(table.fields()).containsEntry("tableProvenance", "mapping");
                    assertThat(table.evidence()).extracting(Evidence::producer).containsExactly("jpa-hibernate");
                });
        assertThat(snapshot.linksUnboundedScan()).filteredOn(link -> "maps_to".equals(link.type()))
                .singleElement().satisfies(link -> assertThat(link.targetId()).isEqualTo(tableId));
    }

    @Test
    void crossQualifierMismatchKeepsBothTablesAndEmitsBoundedDivergenceDiagnostic() throws Exception {
        writeEntity("PatientIdentifier", "@Table(name = \"patient_identifier\")");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE openmrs.patient_identifier (id INT);\n");

        IndexingManifest manifest = index();
        GraphSnapshot snapshot = snapshot();

        // Two distinct db.table artifacts (unqualified mapping + schema-qualified DDL); no silent merge.
        List<String> tableIds = new java.util.ArrayList<>();
        snapshot.artifacts().forEach(a -> {
            if ("db.table".equals(a.kind())) {
                tableIds.add(a.id());
            }
        });
        assertThat(tableIds).containsExactlyInAnyOrder(PATIENT_TABLE,
                "db.table:catalog=@missing;schema=u:OPENMRS;table=u:PATIENT_IDENTIFIER");
        // The divergence diagnostic is preserved (un-normalized) in the manifest diagnostics.
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .contains("jpa.table_qualifier_divergence");
        // The entity link still resolves to the unqualified mapping-side table (not dangling).
        assertThat(snapshot.linksUnboundedScan()).filteredOn(link -> "maps_to".equals(link.type()))
                .singleElement().satisfies(link -> assertThat(link.targetId()).isEqualTo(PATIENT_TABLE));
    }
}
