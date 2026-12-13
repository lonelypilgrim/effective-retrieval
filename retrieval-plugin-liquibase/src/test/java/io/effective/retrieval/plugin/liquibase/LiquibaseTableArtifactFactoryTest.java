package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import org.junit.jupiter.api.Test;

/** Feature 106 US1 (FR-002/003): db.table materialization from a Liquibase createTable. */
class LiquibaseTableArtifactFactoryTest {

    @Test
    void unqualifiedCreateTableYieldsConvergentDbTableArtifact() {
        // SETUP
        ParsedChangelog.ParsedCreateTable createTable =
                new ParsedChangelog.ParsedCreateTable("patient_identifier", null, null, 2, 8);

        // ACTION
        Artifact artifact = LiquibaseTableArtifactFactory.tableArtifact(createTable, "db/tables.xml", "gen-1");

        // VERIFY: id is byte-identical to the SQL/JPA producer (feature-102 identity) so dedup converges.
        String expectedId = ArtifactIds.databaseTable(
                DatabaseTableIdentity.unqualified("patient_identifier", "x"));
        assertThat(artifact.id()).isEqualTo(expectedId);
        assertThat(artifact.kind()).isEqualTo("db.table");
        assertThat(artifact.module()).isEqualTo("root");
        assertThat(artifact.name()).isEqualTo("patient_identifier");
        assertThat(artifact.producer()).isEqualTo("liquibase");
        assertThat(artifact.fields()).containsEntry("tableProvenance", "liquibase");
        assertThat(artifact.fields()).containsEntry("columnCount", 2);
        // searchableText must not leak the encoded id sentinels.
        assertThat(artifact.searchableText()).doesNotContain("@missing").contains("patient_identifier");

        Evidence evidence = artifact.evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("liquibase");
        assertThat(evidence.sourcePath()).isEqualTo("db/tables.xml");
        assertThat(evidence.lineStart()).isEqualTo(8);
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void schemaQualifiedCreateTableCarriesQualifierInIdentity() {
        // SETUP
        ParsedChangelog.ParsedCreateTable createTable =
                new ParsedChangelog.ParsedCreateTable("orders", "openmrs", null, 0, 3);

        // ACTION
        Artifact artifact = LiquibaseTableArtifactFactory.tableArtifact(createTable, "db/q.xml", "gen-1");

        // VERIFY: id == the schema-qualified identity id (distinct from the unqualified one).
        String qualifiedId = ArtifactIds.databaseTable(
                DatabaseTableIdentity.qualified(null, "openmrs", "orders", "x"));
        assertThat(artifact.id()).isEqualTo(qualifiedId);
        assertThat(artifact.id())
                .isNotEqualTo(ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("orders", "x")));
        assertThat(artifact.qualifiedName()).isEqualTo("openmrs.orders");
    }

    @Test
    void differingCaseConvergesToOneIdentity() {
        // SETUP: same physical table named with differing case.
        ParsedChangelog.ParsedCreateTable lower =
                new ParsedChangelog.ParsedCreateTable("patient_identifier", null, null, 0, 1);
        ParsedChangelog.ParsedCreateTable upper =
                new ParsedChangelog.ParsedCreateTable("PATIENT_IDENTIFIER", null, null, 0, 1);

        // ACTION + VERIFY: identical artifact id (case-folded by DatabaseIdentifierComponent).
        assertThat(LiquibaseTableArtifactFactory.tableArtifact(lower, "a.xml", "g").id())
                .isEqualTo(LiquibaseTableArtifactFactory.tableArtifact(upper, "b.xml", "g").id());
    }

    @Test
    void blankTableNameYieldsNoArtifact() {
        // SETUP
        ParsedChangelog.ParsedCreateTable blank =
                new ParsedChangelog.ParsedCreateTable("   ", null, null, 0, 5);

        // ACTION + VERIFY
        assertThat(LiquibaseTableArtifactFactory.tableArtifact(blank, "db/x.xml", "gen-1")).isNull();
    }
}
