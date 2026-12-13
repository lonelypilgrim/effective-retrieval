package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 106 US4 (FR-007/008/009/010): discovery, include composition, file selection, parse failure. */
class LiquibaseArtifactExtractorTest {

    private final LiquibaseArtifactExtractor extractor = new LiquibaseArtifactExtractor();
    private static final Predicate<String> ACCEPT_ALL = p -> true;

    @Test
    void includeComposedChangelogMaterializesFromDefiningFileExactlyOnce(@TempDir Path root) throws Exception {
        // SETUP: master includes child; child is ALSO directly discoverable → must not double-count.
        write(root, "db/master.xml", changelog("<include file=\"db/tables.xml\"/>"));
        write(root, "db/tables.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: one db.table (id-deduped across direct + include), evidence path = the defining file.
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        List<Artifact> tables = result.artifacts().stream().filter(a -> a.id().equals(tableId)).toList();
        assertThat(tables).hasSize(1);
        assertThat(tables.get(0).evidence().get(0).sourcePath()).isEqualTo("db/tables.xml");
        // one changeset artifact, defining file is db/tables.xml.
        List<Artifact> changesets = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).toList();
        assertThat(changesets).hasSize(1);
        assertThat(changesets.get(0).id()).isEqualTo("liquibase.changeset:alice:1:db/tables.xml");
    }

    @Test
    void nonChangelogXmlIsSkippedWithoutParseFailureSpam(@TempDir Path root) throws Exception {
        // SETUP: a plain XML file that is not a Liquibase changelog.
        write(root, "config/app.xml", "<?xml version=\"1.0\"?><application><name>x</name></application>");

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: nothing produced, no parse_failure diagnostic.
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void changesetInExcludedFileIsDropped(@TempDir Path root) throws Exception {
        // SETUP: master (accepted) includes a child whose path is rejected by the accepts predicate.
        write(root, "db/master.xml", changelog("<include file=\"secret/private.xml\"/>"));
        write(root, "secret/private.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="audit_log"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        // accept master but not anything under secret/.
        Predicate<String> accept = p -> !p.startsWith("secret/");

        // ACTION: explicit entry point = master only (so discovery doesn't pick up the child directly).
        LiquibaseArtifactExtractor.Result result =
                extractor.extract(root, new LiquibaseConfig(List.of("db/master.xml")), accept);

        // VERIFY: the excluded child's changeSet contributes nothing (FR-008 library-include bypass).
        assertThat(result.artifacts()).isEmpty();
    }

    @Test
    void malformedChangelogYieldsOneParseFailureAndContinues(@TempDir Path root) throws Exception {
        // SETUP: one malformed changelog + one good changelog.
        write(root, "db/broken.xml",
                "<?xml version=\"1.0\"?><databaseChangeLog><changeSet></databaseChangeLog>");
        write(root, "db/good.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: the good changelog still produced its table; exactly one parse_failure diagnostic.
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        assertThat(result.artifacts().stream().anyMatch(a -> a.id().equals(tableId))).isTrue();
        long parseFailures = result.diagnostics().stream()
                .filter(d -> d.code().equals(LiquibaseDiagnosticCodes.PARSE_FAILURE)).count();
        assertThat(parseFailures).isEqualTo(1);
    }

    /**
     * Feature 338 (FR-005a) — a parse failure means NO line was ever located, yet the diagnostic
     * hardcodes lineStart 1. That must read FILE_LEVEL: the changelog is real, nothing finer is
     * known. The table artifact from the sibling GOOD changelog, whose line came from the parsed
     * {@code <createTable>} element, stays EXACT_LINE — same producer, opposite locality.
     */
    @Test
    void parseFailureEvidenceDeclaresFileLevelForItsFabricatedLine(@TempDir Path root) throws Exception {
        write(root, "db/broken.xml",
                "<?xml version=\"1.0\"?><databaseChangeLog><changeSet></databaseChangeLog>");
        write(root, "db/good.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        Diagnostic parseFailure = result.diagnostics().stream()
                .filter(d -> d.code().equals(LiquibaseDiagnosticCodes.PARSE_FAILURE))
                .findFirst().orElseThrow();
        assertThat(parseFailure.evidence()).hasSize(1);
        Evidence fabricated = parseFailure.evidence().get(0);
        assertThat(fabricated.sourcePath()).isEqualTo("db/broken.xml");
        assertThat(fabricated.lineStart()).isEqualTo(1);
        assertThat(fabricated.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(fabricated.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(fabricated.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);

        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        Evidence located = result.artifacts().stream().filter(a -> a.id().equals(tableId))
                .findFirst().orElseThrow().evidence().get(0);
        assertThat(located.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
    }

    @Test
    void oneChangeSetCreatingTwoTablesYieldsTwoTablesAndOneChangesetWithTwoLinks(@TempDir Path root)
            throws Exception {
        // SETUP
        write(root, "db/multi.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                  <createTable tableName="orders"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: two db.table, one changeset whose createdTableIds carries both → two links downstream.
        long tables = result.artifacts().stream().filter(a -> a.kind().equals("db.table")).count();
        assertThat(tables).isEqualTo(2);
        Artifact changeset = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).findFirst().orElseThrow();
        assertThat(changeset.fields()).containsEntry("createsTableCount", 2);
        assertThat(LiquibaseChangesetArtifactFactory.createsTableLinks(changeset)).hasSize(2);
    }

    @Test
    void twoChangeSetsCreatingSameTableYieldOneTableButTwoChangesets(@TempDir Path root) throws Exception {
        // SETUP: drop+recreate style — same table identity across two changeSets.
        write(root, "db/recreate.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>
                <changeSet id="2" author="bob">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: one db.table (id-deduped), two distinct changeset artifacts.
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        assertThat(result.artifacts().stream().filter(a -> a.id().equals(tableId)).count()).isEqualTo(1);
        assertThat(result.artifacts().stream().filter(a -> a.kind().equals("liquibase.changeset")).count())
                .isEqualTo(2);
    }

    @Test
    void blankTableNameEmitsBudgetedDiagnosticAndNoArtifact(@TempDir Path root) throws Exception {
        // SETUP: a createTable with a whitespace tableName.
        write(root, "db/blank.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="  "><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: no db.table; exactly one blank_table_name diagnostic; the changeset artifact still exists.
        assertThat(result.artifacts()).noneMatch(a -> a.kind().equals("db.table"));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals(LiquibaseDiagnosticCodes.BLANK_TABLE_NAME))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("count", 1));
        assertThat(result.artifacts()).anyMatch(a -> a.kind().equals("liquibase.changeset"));
    }

    // ---- Feature 108 US1: display-name threading + dedup/blank lock-step (FR-002/FR-004/FR-005) ----

    @Test
    void changesetCreatesTablesCarriesDisplayNamesParallelToIds(@TempDir Path root) throws Exception {
        // SETUP: a changeset creating two tables with faithful (lower-case) display names.
        write(root, "db/multi.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                  <createTable tableName="person_name"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: createsTables == the display names, parallel-in-membership to createdTableIds.
        Artifact changeset = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).findFirst().orElseThrow();
        assertThat(changeset.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("person", "person_name"));
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) changeset.fields()
                .get(LiquibaseChangesetArtifactFactory.CREATED_TABLE_IDS_FIELD);
        assertThat(ids).hasSize(2);
        assertThat(changeset.searchableText()).isEqualTo("alice 1 db/multi.xml person person_name");
    }

    @Test
    void blankTableNameContributesNeitherIdNorNameButStillCountsBlank(@TempDir Path root) throws Exception {
        // SETUP: one good table + one blank-named createTable in the same changeset.
        write(root, "db/blankmix.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="orders"><column name="id" type="int"/></createTable>
                  <createTable tableName="  "><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: only "orders" in createsTables; the blank still increments liquibase.blank_table_name.
        Artifact changeset = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).findFirst().orElseThrow();
        assertThat(changeset.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("orders"));
        assertThat(changeset.fields()).containsEntry("createsTableCount", 1);
        assertThat(changeset.searchableText()).isEqualTo("alice 1 db/blankmix.xml orders");
        assertThat(result.diagnostics())
                .filteredOn(d -> d.code().equals(LiquibaseDiagnosticCodes.BLANK_TABLE_NAME))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("count", 1));
    }

    @Test
    void sameTableNameTwiceInOneChangesetIsListedOnceInBothLists(@TempDir Path root) throws Exception {
        // SETUP: two createTable elements of the same identity in one changeSet.
        write(root, "db/dup.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: one entry in BOTH createsTables and createdTableIds (lock-step dedup).
        Artifact changeset = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).findFirst().orElseThrow();
        assertThat(changeset.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("person"));
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) changeset.fields()
                .get(LiquibaseChangesetArtifactFactory.CREATED_TABLE_IDS_FIELD);
        assertThat(ids).hasSize(1);
        assertThat(changeset.searchableText()).isEqualTo("alice 1 db/dup.xml person");
    }

    @Test
    void quotedMixedCaseTableNameIsCarriedFaithfullyNotUppercased(@TempDir Path root) throws Exception {
        // SETUP: a quoted/mixed-case display name; the encoded db.table id uppercases it, the name must not.
        write(root, "db/quoted.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="Global_Property"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: createsTables carries the faithful original case; searchableText too.
        Artifact changeset = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).findFirst().orElseThrow();
        assertThat(changeset.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("Global_Property"));
        assertThat(changeset.searchableText()).isEqualTo("alice 1 db/quoted.xml Global_Property");
    }

    // ---- Feature 108 US2: searchPath filesystem resolution + single budgeted WARN (FR-008/FR-010, SC-007) ----

    @Test
    void validInProjectSearchRootResolvesWrapperIncludeWithNoMalformedWarn(@TempDir Path root)
            throws Exception {
        // SETUP: a wrapper whose include is resource-root-relative; the resource root is in-project + exists.
        write(root, "api/src/main/resources/master.xml", changelog("<include file=\"org/openmrs/t.xml\"/>"));
        write(root, "api/src/main/resources/org/openmrs/t.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="global_property"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(
                List.of("api/src/main/resources/master.xml"), List.of("api/src/main/resources"), false);

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, config, ACCEPT_ALL);

        // VERIFY: the included table materialized; NO malformed_settings WARN; NO parse_failure.
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("global_property", "x"));
        assertThat(result.artifacts().stream().anyMatch(a -> a.id().equals(tableId))).isTrue();
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS));
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(LiquibaseDiagnosticCodes.PARSE_FAILURE));
    }

    @Test
    void escapingSearchRootIsSkippedWithExactlyOneMalformedWarn(@TempDir Path root) throws Exception {
        // SETUP: a searchPath entry that escapes the project root (least-privilege rejection, FR-008).
        write(root, "db/good.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(List.of(), List.of("../outside"), false);

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, config, ACCEPT_ALL);

        // VERIFY: exactly one malformed_settings WARN (count=1); the valid discovery still produced the table.
        assertThat(result.diagnostics())
                .filteredOn(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("skippedCount", 1));
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        assertThat(result.artifacts().stream().anyMatch(a -> a.id().equals(tableId))).isTrue();
    }

    @Test
    void nonExistentSearchRootIsSkippedWithExactlyOneMalformedWarn(@TempDir Path root) throws Exception {
        // SETUP: a searchPath entry that is in-project but does not exist on disk.
        write(root, "db/good.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(List.of(), List.of("does/not/exist"), false);

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, config, ACCEPT_ALL);

        // VERIFY: exactly one WARN; run not aborted (the good changelog still parsed).
        assertThat(result.diagnostics())
                .filteredOn(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("skippedCount", 1));
    }

    @Test
    void mixedValidAndMalformedRootsAggregateToOneWarnCountingBothLevels(@TempDir Path root)
            throws Exception {
        // SETUP: a shape-level malformation (searchPathMalformed) PLUS one escaping + one non-existent root,
        // and one valid root → the WARN must aggregate all three skips (1 + 1 + 1) into a single diagnostic.
        write(root, "api/src/main/resources/m.xml", changelog("<include file=\"org/t.xml\"/>"));
        write(root, "api/src/main/resources/org/t.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="orders"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(
                List.of("api/src/main/resources/m.xml"),
                List.of("api/src/main/resources", "../escape", "nope"), true);

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, config, ACCEPT_ALL);

        // VERIFY: exactly one WARN aggregating skippedCount=3 (shape + escape + non-existent); valid root used.
        assertThat(result.diagnostics())
                .filteredOn(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("skippedCount", 3));
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("orders", "x"));
        assertThat(result.artifacts().stream().anyMatch(a -> a.id().equals(tableId))).isTrue();
    }

    @Test
    void searchPathEqualToProjectRootIsADedupedNoOpNotAmbiguityNorMalformed(@TempDir Path root)
            throws Exception {
        // SETUP: a project-root-relative wrapper + include, with searchPath ["."] (== the project root).
        // The project root is already accessor #0; adding it again must NOT make the include ambiguous,
        // and must NOT be flagged as malformed (it is a harmless no-op).
        write(root, "db/master.xml", changelog("<include file=\"db/tables.xml\"/>"));
        write(root, "db/tables.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(List.of("db/master.xml"), List.of("."), false);

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, config, ACCEPT_ALL);

        // VERIFY: the table materialized (no "Found 2 files" ambiguity); no parse_failure; no malformed WARN.
        String tableId = ArtifactIds.databaseTable(DatabaseTableIdentity.unqualified("person", "x"));
        assertThat(result.artifacts().stream().anyMatch(a -> a.id().equals(tableId))).isTrue();
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(LiquibaseDiagnosticCodes.PARSE_FAILURE));
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS));
    }

    @Test
    void zeroMalformationsEmitsNoMalformedSettingsWarn(@TempDir Path root) throws Exception {
        // SETUP: a clean config with no searchPath at all.
        write(root, "db/good.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="person"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: zero malformed_settings diagnostics.
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS));
    }

    @Test
    void discoveryRootsLimitWholeTreeFallbackAndPreserveEvidence(@TempDir Path root) throws Exception {
        // SETUP: discovery is narrowed to custom/resources; a same-shaped changelog under the old
        // whole-project fallback must not be parsed as an entry point.
        write(root, "custom/resources/db/source.xml", changelog("""
                <changeSet id="1" author="source">
                  <createTable tableName="source_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        write(root, "db/default.xml", changelog("""
                <changeSet id="1" author="default">
                  <createTable tableName="default_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(
                root, LiquibaseConfig.DEFAULT, ACCEPT_ALL, List.of(root.resolve("custom/resources")));

        // VERIFY: only the narrowed discovery root contributes artifacts and evidence remains
        // project-root-relative.
        assertThat(result.artifacts()).extracting(Artifact::sourceLocation)
                .containsOnly("custom/resources/db/source.xml");
        assertThat(result.artifacts()).allSatisfy(artifact ->
                assertThat(artifact.evidence().getFirst().sourcePath())
                        .isEqualTo("custom/resources/db/source.xml"));
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void nestedDiscoveryRootsDoNotDuplicateChangesetArtifacts(@TempDir Path root) throws Exception {
        // SETUP: one discovery root contains the other; the same changelog is reachable from both.
        write(root, "resources/db/one.xml", changelog("""
                <changeSet id="1" author="a">
                  <createTable tableName="one_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(
                root, LiquibaseConfig.DEFAULT, ACCEPT_ALL,
                List.of(root.resolve("resources"), root.resolve("resources/db")));

        // VERIFY: entry-point dedup keeps one changeset (and one table) despite the double walk.
        assertThat(result.artifacts())
                .filteredOn(artifact -> artifact.kind().equals("liquibase.changeset"))
                .hasSize(1);
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void discoveryRootOutsideProjectRootIsIgnored(@TempDir Path root, @TempDir Path outside) throws Exception {
        // SETUP: a changelog exists OUTSIDE the project; a root pointing at it must not be walked.
        write(outside, "db/outside.xml", changelog("""
                <changeSet id="1" author="o">
                  <createTable tableName="outside_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(
                root, LiquibaseConfig.DEFAULT, ACCEPT_ALL, List.of(outside));

        // VERIFY: nothing leaks in from outside the indexed project.
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void emptyOrNullDiscoveryRootEntriesFallBackToWholeProjectWalk(@TempDir Path root) throws Exception {
        write(root, "db/found.xml", changelog("""
                <changeSet id="1" author="f">
                  <createTable tableName="found_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));

        // Empty list → whole-project fallback; a null entry inside a list is skipped, and a list of
        // only-null entries therefore discovers nothing.
        LiquibaseArtifactExtractor.Result viaEmpty = extractor.extract(
                root, LiquibaseConfig.DEFAULT, ACCEPT_ALL, List.of());
        java.util.List<Path> nullEntry = new java.util.ArrayList<>();
        nullEntry.add(null);
        LiquibaseArtifactExtractor.Result viaNullEntry = extractor.extract(
                root, LiquibaseConfig.DEFAULT, ACCEPT_ALL, nullEntry);

        assertThat(viaEmpty.artifacts())
                .filteredOn(artifact -> artifact.kind().equals("liquibase.changeset"))
                .hasSize(1);
        assertThat(viaNullEntry.artifacts()).isEmpty();
        assertThat(viaEmpty.diagnostics()).isEmpty();
        assertThat(viaNullEntry.diagnostics()).isEmpty();
    }

    @Test
    void explicitChangelogsBypassDiscoveryRootNarrowing(@TempDir Path root) throws Exception {
        // SETUP: an explicit changelog outside the (narrow) discovery roots must still be parsed —
        // explicit configuration outranks discovery scope.
        write(root, "db/explicit.xml", changelog("""
                <changeSet id="1" author="e">
                  <createTable tableName="explicit_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        LiquibaseConfig config = new LiquibaseConfig(List.of("db/explicit.xml"));

        LiquibaseArtifactExtractor.Result result = extractor.extract(
                root, config, ACCEPT_ALL, List.of(root.resolve("custom/resources")));

        assertThat(result.artifacts())
                .filteredOn(artifact -> artifact.kind().equals("liquibase.changeset"))
                .hasSize(1);
        assertThat(result.diagnostics()).isEmpty();
    }

    // ==== Feature 145: referenced-table content-token coverage (parsed end-to-end) ====

    private static Artifact changeset(LiquibaseArtifactExtractor.Result result, String id) {
        return result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset") && a.id().endsWith(id))
                .findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<String> field(Artifact a, String key) {
        Object v = a.fields().get(key);
        return v == null ? null : (List<String>) v;
    }

    @Test
    void addColumnReferencedTableJoinsContentTokensButNotCreatesNorSearchableText(@TempDir Path root)
            throws Exception {
        // SETUP: changeSet creates `widget` and adds a column to `gadget` (referenced, not created).
        write(root, "db/c.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="widget"><column name="id" type="int"/></createTable>
                  <addColumn tableName="gadget"><column name="email" type="varchar(50)"/></addColumn>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: union content tokens = created-first then referenced; referencesTables=[gadget];
        // createsTables=[widget]; searchableText carries ONLY the created name (FR-013); column name absent.
        Artifact cs = changeset(result, "alice:1:db/c.xml");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("widget", "gadget");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("gadget");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD))
                .containsExactly("widget");
        assertThat(cs.searchableText()).isEqualTo("alice 1 db/c.xml widget");
        assertThat(field(cs, SearchContentTokens.FIELD)).doesNotContain("email");
    }

    @Test
    void foreignKeyReferencesBaseAndReferencedButMaterializesNoDbTableForThem(@TempDir Path root)
            throws Exception {
        // SETUP: a changeSet that only adds an FK (base `widget` → referenced `category`); creates nothing.
        write(root, "db/fk.xml", changelog("""
                <changeSet id="1" author="bob">
                  <addForeignKeyConstraint baseTableName="widget" baseColumnNames="cat_id"
                      referencedTableName="category" referencedColumnNames="id" constraintName="fk_w_c"/>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: both tables referenced (base then referenced); NO db.table materialized (T020/FR-006);
        // no creates_table link.
        Artifact cs = changeset(result, "bob:1:db/fk.xml");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("widget", "category");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("widget", "category");
        assertThat(result.artifacts()).noneMatch(a -> a.kind().equals("db.table"));
        assertThat(LiquibaseChangesetArtifactFactory.createsTableLinks(cs)).isEmpty();
    }

    @Test
    void renameTableReferencesBothOldAndNewNames(@TempDir Path root) throws Exception {
        // SETUP
        write(root, "db/rn.xml", changelog("""
                <changeSet id="1" author="carl">
                  <renameTable oldTableName="gizmo" newTableName="sprocket"/>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: a query for either old or new name reaches the changeset (both content tokens present).
        Artifact cs = changeset(result, "carl:1:db/rn.xml");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("gizmo", "sprocket");
    }

    @Test
    void addLookupTableNewTableIsReferencedContentOnlyNotCreated(@TempDir Path root) throws Exception {
        // SETUP: lookup-table change references an existing table AND introduces a new one — but per FR-006
        // its new table is a REFERENCE (content-only), NOT a <createTable> creation.
        write(root, "db/lk.xml", changelog("""
                <changeSet id="1" author="dana">
                  <addLookupTable existingTableName="source_tbl" existingColumnName="code"
                      newTableName="lookup_tbl" newColumnName="code" newColumnDataType="varchar(50)"/>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: both names are references; createsTables empty; NO db.table for the new table; no link.
        Artifact cs = changeset(result, "dana:1:db/lk.xml");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("lookup_tbl", "source_tbl");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD)).isEmpty();
        assertThat(result.artifacts()).noneMatch(a -> a.kind().equals("db.table"));
        assertThat(LiquibaseChangesetArtifactFactory.createsTableLinks(cs)).isEmpty();
    }

    @Test
    void sameTableReferencedByTwoChangeTypesIsListedOnce(@TempDir Path root) throws Exception {
        // SETUP: addColumn + createIndex both reference `widget`.
        write(root, "db/dup.xml", changelog("""
                <changeSet id="1" author="erin">
                  <addColumn tableName="widget"><column name="email" type="varchar(50)"/></addColumn>
                  <createIndex tableName="widget" indexName="ix_w"><column name="email"/></createIndex>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: widget appears exactly once (dedup across change types).
        Artifact cs = changeset(result, "erin:1:db/dup.xml");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("widget");
    }

    @Test
    void dataChangeInsertTargetTableIsCapturedAsReferencedContentToken(@TempDir Path root) throws Exception {
        // SETUP: a data-manipulation change (insert) targeting `widget` — the spec edge case (data changes
        // expose getTableName, so the target table is a genuine reference). The whole-token-vs-substring
        // CONTENT property itself is covered by feature 144's ContentMatchSearchTest.
        write(root, "db/ins.xml", changelog("""
                <changeSet id="1" author="ivan">
                  <insert tableName="widget"><column name="id" valueNumeric="1"/></insert>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: widget is a referenced content token; nothing is created.
        Artifact cs = changeset(result, "ivan:1:db/ins.xml");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("widget");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("widget");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD)).isEmpty();
        assertThat(result.artifacts()).noneMatch(a -> a.kind().equals("db.table"));
    }

    @Test
    void mixedCaseCreatedAndReferencedNamesArePreservedFaithfullyEndToEnd(@TempDir Path root)
            throws Exception {
        // SETUP: a mixed-case created table `Widget` + an addColumn referencing mixed-case `Gadget`. End-to-end
        // (real parse): faithful case must survive into both fields and the union; `Widget` (created) must NOT
        // leak into referencesTables even though display-vs-raw name handling differs.
        write(root, "db/case.xml", changelog("""
                <changeSet id="1" author="jane">
                  <createTable tableName="Widget"><column name="id" type="int"/></createTable>
                  <addColumn tableName="Gadget"><column name="email" type="varchar(50)"/></addColumn>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: faithful case; Widget only in createsTables, Gadget only in referencesTables; union ordered.
        Artifact cs = changeset(result, "jane:1:db/case.xml");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD))
                .containsExactly("Widget");
        assertThat(field(cs, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("Gadget");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("Widget", "Gadget");
        assertThat(cs.searchableText()).isEqualTo("jane 1 db/case.xml Widget");
    }

    @Test
    void changesetWithNoTableReferenceOmitsBothKeys(@TempDir Path root) throws Exception {
        // SETUP: a raw-SQL changeset references no table via a typed accessor.
        write(root, "db/sql.xml", changelog("""
                <changeSet id="1" author="fred">
                  <sql>UPDATE config SET v = 1 WHERE k = 'x'</sql>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: neither content tokens nor referencesTables are present.
        Artifact cs = changeset(result, "fred:1:db/sql.xml");
        assertThat(cs.fields()).doesNotContainKey(SearchContentTokens.FIELD);
        assertThat(cs.fields()).doesNotContainKey(LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD);
    }

    @Test
    void reindexingTheSameChangelogIsByteIdentical(@TempDir Path root) throws Exception {
        // SETUP: a mixed changeset (create + addColumn + FK).
        write(root, "db/mix.xml", changelog("""
                <changeSet id="1" author="gail">
                  <createTable tableName="widget"><column name="id" type="int"/></createTable>
                  <addColumn tableName="gadget"><column name="email" type="varchar(50)"/></addColumn>
                  <addForeignKeyConstraint baseTableName="gadget" baseColumnNames="cat_id"
                      referencedTableName="category" referencedColumnNames="id" constraintName="fk_g_c"/>
                </changeSet>"""));

        // ACTION: two independent extraction runs.
        Artifact first = changeset(
                extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL), "gail:1:db/mix.xml");
        Artifact second = changeset(
                extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL), "gail:1:db/mix.xml");

        // VERIFY: byte-identical artifact incl. token list AND order (SC-004; LinkedHashSet, not HashSet).
        assertThat(first).isEqualTo(second);
        assertThat(field(first, SearchContentTokens.FIELD)).containsExactly("widget", "gadget", "category");
        assertThat(field(first, LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD))
                .containsExactly("gadget", "category");
    }

    @Test
    void includeReReachedChangesetHasByteIdenticalReferencedTokens(@TempDir Path root) throws Exception {
        // SETUP: a child (directly discoverable) ALSO pulled in via <include> from a master.
        write(root, "db/master.xml", changelog("<include file=\"db/child.xml\"/>"));
        write(root, "db/child.xml", changelog("""
                <changeSet id="1" author="hana">
                  <addColumn tableName="widget"><column name="email" type="varchar(50)"/></addColumn>
                </changeSet>"""));

        // ACTION
        LiquibaseArtifactExtractor.Result result = extractor.extract(root, LiquibaseConfig.DEFAULT, ACCEPT_ALL);

        // VERIFY: exactly one changeset artifact (id-deduped across direct + include), defining file = child;
        // its referenced tokens are stable.
        List<Artifact> changesets = result.artifacts().stream()
                .filter(a -> a.kind().equals("liquibase.changeset")).toList();
        assertThat(changesets).hasSize(1);
        Artifact cs = changesets.get(0);
        assertThat(cs.id()).isEqualTo("liquibase.changeset:hana:1:db/child.xml");
        assertThat(field(cs, SearchContentTokens.FIELD)).containsExactly("widget");
    }

    private static String changelog(String body) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                """ + body + "\n</databaseChangeLog>\n";
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
