package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 288 (T004, FR-005/FR-005a, AC-005) — artifact-phase mint. The factory derives {@code db.table}
 * artifacts from {@code config.property} artifacts' stored {@code value} field via the SHARED
 * {@link io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor}, so the minted node id is
 * byte-identical to the link target id (INV-1, cross-checked in
 * {@link SqlConfigTableIdentityContractTest}).
 */
class SqlConfigTableArtifactFactoryTest {

    private static final String CMS_RESOURCES_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:CMS_RESOURCES";

    @Test
    void cleanConfigSqlMintsOneInferredTableWithProvenanceFieldAndNodeEvidence() {
        Artifact property = property("db.query.resources", "SELECT id FROM CMS_RESOURCES",
                "src/main/resources/opencms.properties", 12, 12);

        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property));

        assertThat(tables).singleElement().satisfies(table -> {
            assertThat(table.id()).isEqualTo(CMS_RESOURCES_ID);
            assertThat(table.kind()).isEqualTo("db.table");
            assertThat(table.module()).isEqualTo("root");
            assertThat(table.fields()).containsEntry("tableProvenance", "config.sql");
            assertThat(table.evidence()).singleElement().satisfies(ev -> {
                assertThat(ev.producer()).isEqualTo("sqlconfig");
                assertThat(ev.sourcePath()).isEqualTo("src/main/resources/opencms.properties");
                assertThat(ev.lineStart()).isEqualTo(12);
                assertThat(ev.lineEnd()).isEqualTo(12);
                assertThat(ev.reason()).isEqualTo("Materialized db.table from config SQL statement");
                assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
            });
        });
    }

    @Test
    void nonConfigSqlValueMintsNothing() {
        Artifact property = property("feature.flag", "enabled",
                "src/main/resources/app.properties", 3, 3);

        assertThat(SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property))).isEmpty();
    }

    @Test
    void redactedValueMintsNothing() {
        Artifact property = property("db.password", "[REDACTED]",
                "src/main/resources/app.properties", 1, 1);

        assertThat(SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property))).isEmpty();
    }

    @Test
    void tablePositionMacroMintsNoTable() {
        Artifact property = property("db.query.dynamic", "SELECT * FROM ${tableName}",
                "src/main/resources/opencms.properties", 5, 5);

        assertThat(SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property))).isEmpty();
    }

    /**
     * <b>Re-pointed by feature 355, not weakened.</b> This case pinned the pass-global contract: one
     * node per identity, carrying the FIRST referencing property's evidence. That contract was the
     * defect — it made a table's provenance depend on which other files were in the pass, so a full
     * rebuild attributed {@code CMS_RESOURCES} to {@code a.properties} while an incremental pass with
     * only {@code b.properties} changed attributed the same id to {@code b.properties} (ROADMAP #217,
     * D2).
     *
     * <p>The factory now mints one node per <b>(file, identity)</b> — the shape {@code liquibase},
     * {@code mybatis} and {@code jpa-hibernate} already use — and the coordinator's union dedup merges
     * them, unioning their evidence deterministically. The GRAPH-level outcome this case originally
     * protected is unchanged and is now asserted where it actually happens: first-wins survivor and
     * merged evidence, in {@code ConfigSqlTableIncrementalParityTest}.
     */
    @Test
    void multiplePropertiesSameIdentityMintOnePerFileSharingOneId() {
        // clean (INFERRED) first, then a dynamic-shaped (HEURISTIC) reference to the SAME table.
        Artifact clean = property("db.query.resources", "SELECT id FROM CMS_RESOURCES",
                "src/main/resources/a.properties", 10, 10);
        Artifact dynamic = property("db.query.resources.alt",
                "SELECT id FROM CMS_RESOURCES WHERE parent = ${parentId}",
                "src/main/resources/b.properties", 20, 20);

        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(clean, dynamic));

        assertThat(tables).hasSize(2);
        // One id, two contributors — that collision is what lets the union dedup merge them, and a
        // file-qualified id would silently defeat it.
        assertThat(tables).extracting(Artifact::id).containsOnly(CMS_RESOURCES_ID);
        assertThat(tables).extracting(a -> a.evidence().getFirst().sourcePath())
                .containsExactly("src/main/resources/a.properties", "src/main/resources/b.properties");
        assertThat(tables).extracting(a -> a.evidence().getFirst().lineStart()).containsExactly(10, 20);
        // Each file keeps its OWN confidence; the strongest still wins at the graph level because
        // dedup retains the first occurrence.
        assertThat(tables.getFirst().evidence().getFirst().confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void mintedNodeIdEqualsArtifactIdsDatabaseTableOverTheSalvagedIdentity() {
        Artifact property = property("db.query.orders", "SELECT * FROM SALES.ORDERS",
                "src/main/resources/opencms.properties", 1, 1);

        Artifact table = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property)).getFirst();

        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "SALES", "ORDERS", "config.sql");
        assertThat(table.id()).isEqualTo(ArtifactIds.databaseTable(identity));
    }

    @Test
    void mintedNodeFieldsCarryTheFullIdentityFieldSetAlongsideProvenance() {
        Artifact property = property("db.query.orders", "SELECT * FROM SALES.ORDERS",
                "src/main/resources/opencms.properties", 1, 1);

        Artifact table = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property)).getFirst();

        // The node's fields are the FULL DatabaseTableIdentity.fields() (qualifier detail an agent needs
        // to disambiguate the table), not just the additive tableProvenance marker.
        assertThat(table.fields())
                .containsEntry("tableOriginal", "ORDERS")
                .containsEntry("tableNormalized", "ORDERS")
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true)
                .containsEntry("qualifierSource", "config.sql")
                .containsEntry("tableProvenance", "config.sql");
        assertThat(table.name()).isEqualTo("ORDERS");
        assertThat(table.qualifiedName()).isEqualTo("SALES.ORDERS");
    }

    static Artifact property(String key, String value, String sourcePath, int lineStart, int lineEnd) {
        Evidence evidence = new Evidence("properties", sourcePath, lineStart, lineEnd, key,
                "Configuration property declaration", Confidence.EXACT);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("key", key);
        fields.put("value", value);
        String searchable = value.isEmpty() ? key : key + " " + value;
        return new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                "Configuration property " + key, searchable, sourcePath,
                Map.copyOf(fields), "properties", "artifacts-1", List.of(evidence));
    }
}
