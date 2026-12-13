package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 106 cross-plugin runtime coverage (US1/US2/US3): a table defined in a Liquibase XML changelog
 * converges with a SQL {@code CREATE TABLE} and a JPA {@code @Table} of the same identity into exactly one
 * {@code db.table} (merged evidence), the entity {@code maps_to} link resolves to it, and the
 * {@code entity → table → changeset} chain is traversable via the {@code changeset.creates_table} link.
 * Runs the real {@code ServiceLoader<RetrievalPlugin>} set (proving the new plugin is wired into
 * retrieval-tests and the distribution).
 */
class Feature106LiquibasePluginRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String PATIENT_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:PATIENT_IDENTIFIER";

    private IndexingManifest index() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private void writeLiquibase(String changeSetBody) throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/changelog.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<databaseChangeLog\n"
                        + "    xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n"
                        + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                        + "    xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n"
                        + "        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd\">\n"
                        + changeSetBody
                        + "</databaseChangeLog>\n");
    }

    private void writeEntity(String simpleName, String tableName) throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile(
                "src/main/java/org/acme/" + simpleName + ".java",
                "package org.acme;\n"
                        + "import jakarta.persistence.Entity;\n"
                        + "import jakarta.persistence.Table;\n"
                        + "@Entity\n@Table(name = \"" + tableName + "\")\n"
                        + "public class " + simpleName + " {\n}\n");
    }

    @Test
    void liquibaseTableConvergesWithSqlAndJpaIntoOneDbTableWithMergedEvidence() throws Exception {
        // SETUP: same physical table from THREE producers at the same (unqualified) identity.
        writeLiquibase("  <changeSet id=\"1\" author=\"alice\">\n"
                + "    <createTable tableName=\"patient_identifier\">\n"
                + "      <column name=\"id\" type=\"int\"/>\n"
                + "    </createTable>\n"
                + "  </changeSet>\n");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE patient_identifier (id INT);\n");
        writeEntity("PatientIdentifier", "patient_identifier");

        // ACTION
        index();
        GraphSnapshot snapshot = snapshot();

        // VERIFY US2: exactly one db.table for the shared identity, carrying all three producers' evidence.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(PATIENT_TABLE);
                    assertThat(table.evidence()).extracting(Evidence::producer)
                            .contains("liquibase", "sql-schema", "jpa-hibernate");
                });
        // US3: the entity's maps_to link resolves to the one converged table (no dangling).
        assertThat(snapshot.linksUnboundedScan()).filteredOn(link -> "maps_to".equals(link.type()))
                .singleElement().satisfies(link -> assertThat(link.targetId()).isEqualTo(PATIENT_TABLE));
    }

    @Test
    void changesetChainReachesTheConvergedTable() throws Exception {
        // SETUP: only Liquibase defines the table → entity → table → changeset chain end-to-end.
        writeLiquibase("  <changeSet id=\"42\" author=\"bob\">\n"
                + "    <createTable tableName=\"patient_identifier\">\n"
                + "      <column name=\"id\" type=\"int\"/>\n"
                + "    </createTable>\n"
                + "  </changeSet>\n");
        writeEntity("PatientIdentifier", "patient_identifier");

        index();
        GraphSnapshot snapshot = snapshot();

        // The changeset artifact exists with the stable id.
        String changesetId = "liquibase.changeset:bob:42:db/changelog.xml";
        assertThat(snapshot.artifacts())
                .filteredOn(a -> "liquibase.changeset".equals(a.kind()))
                .singleElement().satisfies(c -> assertThat(c.id()).isEqualTo(changesetId));
        // Exactly one changeset.creates_table link from that changeset to the converged db.table.
        List<Link> creates = new java.util.ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if ("changeset.creates_table".equals(l.type())) {
                creates.add(l);
            }
        });
        assertThat(creates).singleElement().satisfies(l -> {
            assertThat(l.sourceId()).isEqualTo(changesetId);
            assertThat(l.targetId()).isEqualTo(PATIENT_TABLE);
        });
        // ...and the entity maps_to the same table → entity → table → changeset is fully connected.
        assertThat(snapshot.linksTo(PATIENT_TABLE)).extracting(Link::type)
                .contains("maps_to", "changeset.creates_table");
    }

    @Test
    void liquibaseFreeProjectIsUnaffected() throws Exception {
        // SC-006 non-regression: with no changelog, the Liquibase plugin produces nothing.
        writeEntity("Account", "account");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE account (id INT);\n");

        index();
        GraphSnapshot snapshot = snapshot();

        assertThat(snapshot.artifacts()).noneMatch(a -> "liquibase.changeset".equals(a.kind()));
        assertThat(snapshot.artifacts()).noneMatch(a -> "liquibase".equals(a.producer()));
        // The account table is still exactly one db.table (sql + jpa converge), unaffected by the plugin.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(t -> assertThat(t.id())
                        .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT"));
    }
}
