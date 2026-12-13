package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 108 cross-plugin runtime coverage (US1/US2): drives the REAL {@link IndexingCoordinator} +
 * {@code ServiceLoader<RetrievalPlugin>} set over hand-authored fixtures.
 *
 * <p>US1 (SC-001/SC-003): a changeset creating {@code global_property} is found by a typed Lucene
 * {@code search("global_property", "liquibase.changeset")}, and the additive table-name search still returns
 * the {@code db.table} artifact (no demote/drop). The search MUST go through Lucene (the authoritative source
 * of {@code searchableText}), NOT the graph snapshot (which drops searchableText per feature 054).
 *
 * <p>US2 (SC-004): a wrapper changelog whose {@code <include>} is resource-root-relative parses with ZERO
 * {@code liquibase.parse_failure} once its resource root is on {@code pluginSettings.liquibase.searchPath},
 * and the included table is materialized.
 */
class Feature108LiquibaseConsumabilityRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();
    private static final String GLOBAL_PROPERTY_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:GLOBAL_PROPERTY";

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private LuceneArtifactSearch index() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        new IndexingCoordinator(lucene, new GraphSnapshotStore(), new IndexingManifestStore(), plugins())
                .index(projectRoot);
        return lucene;
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private static io.effective.retrieval.core.api.model.Artifact onlyChangeset(GraphSnapshot snapshot) {
        io.effective.retrieval.core.api.model.Artifact found = null;
        for (io.effective.retrieval.core.api.model.Artifact a : snapshot.artifacts()) {
            if ("liquibase.changeset".equals(a.kind())) {
                if (found != null) {
                    throw new AssertionError("expected exactly one liquibase.changeset artifact");
                }
                found = a;
            }
        }
        if (found == null) {
            throw new AssertionError("no liquibase.changeset artifact found");
        }
        return found;
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String changelog(String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<databaseChangeLog\n"
                + "    xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n"
                + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                + "    xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n"
                + "        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd\">\n"
                + body + "\n</databaseChangeLog>\n";
    }

    @Test
    void changesetIsFoundByCreatedTableNameThroughLucene() throws Exception {
        // SETUP: a changelog whose changeset creates global_property.
        write("db/changelog.xml", changelog("""
                  <changeSet id="1" author="alice">
                    <createTable tableName="global_property"><column name="id" type="int"/></createTable>
                  </changeSet>"""));

        // ACTION
        LuceneArtifactSearch lucene = index();

        // VERIFY US1 (SC-001): the creating changeset is returned by the typed table-name query (count > 0).
        List<RankedResult> changesets =
                lucene.search("global_property", "liquibase.changeset", null, CONTROLS);
        assertThat(changesets).isNotEmpty();
        assertThat(changesets).extracting(RankedResult::id)
                .contains("liquibase.changeset:alice:1:db/changelog.xml");
    }

    @Test
    void tableNameSearchIsAdditiveAndStillReturnsTheDbTable() throws Exception {
        // SETUP: same fixture; an unfiltered search must STILL surface the db.table artifact.
        write("db/changelog.xml", changelog("""
                  <changeSet id="1" author="alice">
                    <createTable tableName="global_property"><column name="id" type="int"/></createTable>
                  </changeSet>"""));

        // ACTION
        LuceneArtifactSearch lucene = index();

        // VERIFY US1 (SC-003): the db.table is present in the unfiltered result set (additive, not demoted).
        List<RankedResult> all = lucene.search("global_property", null, null, CONTROLS);
        assertThat(all).extracting(RankedResult::id).contains(GLOBAL_PROPERTY_TABLE);
        // And the changeset is also present unfiltered.
        assertThat(all).extracting(RankedResult::id)
                .contains("liquibase.changeset:alice:1:db/changelog.xml");
    }

    @Test
    void wrapperIncludeResolvesViaSearchPathAndMaterializesTheTable() throws Exception {
        // SETUP: a wrapper at api/src/main/resources/master.xml whose include is resource-root-relative;
        // the resource root is declared in pluginSettings.liquibase.searchPath.
        write("api/src/main/resources/master.xml", changelog("  <include file=\"org/openmrs/tables.xml\"/>"));
        write("api/src/main/resources/org/openmrs/tables.xml", changelog("""
                  <changeSet id="1" author="alice">
                    <createTable tableName="global_property"><column name="id" type="int"/></createTable>
                  </changeSet>"""));
        write("retrieval-profile.yml",
                "pluginSettings:\n  liquibase:\n    changelogs: [\"api/src/main/resources/master.xml\"]\n"
                        + "    searchPath: [\"api/src/main/resources\"]\n");

        // ACTION
        index();
        GraphSnapshot snapshot = snapshot();

        // VERIFY US2 (SC-004): the included table is materialized exactly once. The changeset is attributed
        // to the path the library resolved the include BY (resource-root-relative org/openmrs/tables.xml, not
        // project-root-relative) — that is the changeSet.getFilePath() the resource accessor reports.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(t -> assertThat(t.id()).isEqualTo(GLOBAL_PROPERTY_TABLE));
        assertThat(snapshot.artifacts()).filteredOn(a -> "liquibase.changeset".equals(a.kind()))
                .singleElement().satisfies(c -> {
                    assertThat(c.id()).isEqualTo("liquibase.changeset:alice:1:org/openmrs/tables.xml");
                    assertThat(c.fields()).containsEntry("createsTables", List.of("global_property"));
                });
    }

    @Test
    void reindexYieldsByteIdenticalChangesetCreatesTablesAndStableLuceneSearch() throws Exception {
        // SETUP (FR-012 / T017 determinism): index the same fixture twice. The graph snapshot drops
        // searchableText (feature 054 FR-004 → always ""), so determinism of the searchable field is proven
        // through Lucene (its authoritative home); the createsTables field IS retained on the snapshot.
        write("db/changelog.xml", changelog("""
                  <changeSet id="1" author="alice">
                    <createTable tableName="person"><column name="id" type="int"/></createTable>
                    <createTable tableName="person_name"><column name="id" type="int"/></createTable>
                  </changeSet>"""));

        // ACTION: two full indexes.
        LuceneArtifactSearch first = index();
        GraphSnapshot firstSnapshot = snapshot();
        LuceneArtifactSearch second = index();
        GraphSnapshot secondSnapshot = snapshot();

        // VERIFY 1: createsTables is byte-identical across re-runs (and exactly the ordered display names).
        var firstChangeset = onlyChangeset(firstSnapshot);
        var secondChangeset = onlyChangeset(secondSnapshot);
        assertThat(secondChangeset.fields().get("createsTables"))
                .isEqualTo(firstChangeset.fields().get("createsTables"))
                .isEqualTo(List.of("person", "person_name"));

        // VERIFY 2: the searchable field is stable through Lucene — both names still find the changeset, by
        // the SAME id, on a re-index (the appended display-name searchableText is deterministic).
        String changesetId = "liquibase.changeset:alice:1:db/changelog.xml";
        for (String term : List.of("person", "person_name")) {
            assertThat(first.search(term, "liquibase.changeset", null, CONTROLS))
                    .extracting(RankedResult::id).contains(changesetId);
            assertThat(second.search(term, "liquibase.changeset", null, CONTROLS))
                    .extracting(RankedResult::id).contains(changesetId);
        }
    }
}
