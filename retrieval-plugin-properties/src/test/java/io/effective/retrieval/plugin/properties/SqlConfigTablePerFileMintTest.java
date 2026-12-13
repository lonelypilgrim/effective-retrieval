package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 355 (FR-004 / FR-007). {@code db.table} artifacts salvaged from config SQL are minted per
 * REFERENCING FILE, so each file's cached entry carries its own contribution and an incremental pass
 * presents the union dedup the same multiset a full rebuild does.
 */
class SqlConfigTablePerFileMintTest {

    private static Artifact property(String relpath, String key, String value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("key", key);
        fields.put("value", value);
        Evidence evidence = new Evidence("properties", relpath, 1, 1, key, "declared", Confidence.EXACT);
        return new Artifact("config.property:" + relpath + "#" + key, "config.property", "root", key, key,
                "summary", key, relpath, fields, "properties", "gen-1", List.of(evidence));
    }

    @Test
    void twoFilesReferencingOneTableMintTwoArtifactsSharingOneId() {
        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("a.properties", "q1", "SELECT id FROM patient WHERE a = 1"),
                property("b.properties", "q2", "SELECT name FROM patient WHERE b = 2")));

        assertThat(tables).hasSize(2);
        // Kill criterion 2, and it must be explicit: a file-qualified id would make the incremental
        // and full paths agree with each other and be wrong, greening every test in this feature and
        // failing only at the corpus gate.
        assertThat(tables).extracting(Artifact::id).containsOnly("db.table:catalog=@missing;schema=@missing;table=u:PATIENT");
        assertThat(tables).extracting(Artifact::sourceLocation)
                .containsExactly("a.properties", "b.properties");
        assertThat(tables).allSatisfy(table ->
                assertThat(table.evidence()).singleElement()
                        .satisfies(e -> assertThat(e.sourcePath()).isEqualTo(table.sourceLocation())));
    }

    @Test
    void oneFileReferencingOneTableTwiceMintsOneArtifact() {
        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("a.properties", "q1", "SELECT id FROM patient WHERE a = 1"),
                property("a.properties", "q2", "SELECT name FROM patient WHERE b = 2")));
        assertThat(tables).hasSize(1);
        assertThat(tables.getFirst().sourceLocation()).isEqualTo("a.properties");
    }

    @Test
    void oneFileReferencingTwoTablesMintsTwo() {
        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("a.properties", "q1", "SELECT id FROM patient"),
                property("a.properties", "q2", "SELECT id FROM visit")));
        assertThat(tables).extracting(Artifact::name).containsExactlyInAnyOrder("patient", "visit");
    }

    /**
     * FR-007. Renaming this producer to the plugin id would satisfy the incremental reload filter
     * without FR-002's fix and would make every other test in this feature pass — while silently
     * changing `byProducer` manifest counts, every minted table's evidence producer, and the
     * distinction `tableProvenance="config.sql"` exists to carry. A guard over a SYNTHETIC producer
     * cannot catch that; this assertion lives beside the real factory because that is where the
     * shortcut would be taken.
     */
    @Test
    void theProducerStringIsPreserved() {
        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("a.properties", "q1", "SELECT id FROM patient")));
        assertThat(tables).singleElement().satisfies(table -> {
            assertThat(table.producer()).isEqualTo("sqlconfig");
            assertThat(table.evidence().getFirst().producer()).isEqualTo("sqlconfig");
            assertThat(table.fields()).containsEntry("tableProvenance", "config.sql");
        });
    }

    /**
     * Feature 355 final review, I8. {@code Accum.strengthen} — strongest confidence wins for one
     * table within one file — was asserted only by the pass-global case this feature re-pointed, whose
     * two properties lived in DIFFERENT files. After per-file minting they no longer meet, so deleting
     * `strengthen`'s body kept the whole suite green. This restores the pin with both references in
     * the SAME file, which is the only place the accumulator can still merge them.
     */
    @Test
    void withinOneFileTheStrongestConfidenceWins() {
        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("a.properties", "dynamic", "SELECT id FROM patient WHERE x = ${p}"),
                property("a.properties", "clean", "SELECT id FROM patient WHERE x = 1")));

        assertThat(tables).singleElement().satisfies(table ->
                assertThat(table.evidence().getFirst().confidence())
                        .as("INFERRED (the clean reference) must beat HEURISTIC (the dynamic one) "
                                + "regardless of which was encountered first")
                        .isEqualTo(Confidence.INFERRED));
    }

    /** Feature 355 D3, through the factory: a UI string is not a table. */
    @Test
    void aUiStringBeginningWithUpdateMintsNothing() {
        assertThat(SqlConfigTableArtifactFactory.tablesFromProperties(List.of(
                property("m.properties", "ui", "Update the concept index")))).isEmpty();
    }
}
