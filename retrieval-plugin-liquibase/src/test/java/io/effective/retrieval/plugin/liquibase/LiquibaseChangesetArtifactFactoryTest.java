package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 106 US3 (FR-005/006): changeset artifact + changeset.creates_table link. */
class LiquibaseChangesetArtifactFactoryTest {

    @Test
    void changesetArtifactHasStableIdAndFields() {
        // SETUP
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "bob", "42", "db/changelog.xml", 7, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY
        assertThat(artifact.id()).isEqualTo("liquibase.changeset:bob:42:db/changelog.xml");
        assertThat(artifact.kind()).isEqualTo("liquibase.changeset");
        assertThat(artifact.module()).isEqualTo("root");
        assertThat(artifact.fields()).containsEntry("changesetId", "42")
                .containsEntry("changesetAuthor", "bob")
                .containsEntry("changesetFile", "db/changelog.xml")
                .containsEntry("createsTableCount", 0);
        assertThat(artifact.evidence().get(0).lineStart()).isEqualTo(7);
        assertThat(artifact.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void changesetWithCreateTableEmitsExactlyOneCreatesTableLink() {
        // SETUP: a changeset creating one table (the table id as a materialized artifact would carry it).
        ParsedChangelog.ParsedCreateTable createTable =
                new ParsedChangelog.ParsedCreateTable("orders", null, null, 0, 9);
        String tableId = LiquibaseTableArtifactFactory.tableArtifact(createTable, "db/c.xml", "gen-1").id();
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "bob", "42", "db/c.xml", 7, List.of(createTable));
        Artifact changesetArtifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(tableId), List.of(9), List.of("orders"), "gen-1");

        // ACTION
        List<Link> links = LiquibaseChangesetArtifactFactory.createsTableLinks(changesetArtifact);

        // VERIFY: exactly one link, correct type/source/target/confidence/evidence.
        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("changeset.creates_table");
        assertThat(link.sourceId()).isEqualTo("liquibase.changeset:bob:42:db/c.xml");
        assertThat(link.targetId()).isEqualTo(tableId);
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.id()).isEqualTo("liquibase.changeset:bob:42:db/c.xml:creates_table:" + tableId);
        assertThat(link.evidence().get(0).lineStart()).isEqualTo(9);
    }

    @Test
    void changesetWithNoCreateTableEmitsNoLink() {
        // SETUP
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "alice", "1", "db/c.xml", 3, List.of());
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // ACTION + VERIFY: the provenance artifact still exists (asserted by id), but zero links.
        assertThat(artifact.id()).isEqualTo("liquibase.changeset:alice:1:db/c.xml");
        assertThat(LiquibaseChangesetArtifactFactory.createsTableLinks(artifact)).isEmpty();
    }

    // ---- Feature 108 US1: created-table display names in searchableText + createsTables (FR-001..005) ----

    @Test
    void singleCreatedTableNameIsAppendedToSearchableTextAndCreatesTables() {
        // SETUP: a changeset creating one table, display name "global_property".
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "alice", "1", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:x"), List.of(9), List.of("global_property"), "gen-1");

        // VERIFY: full searchableText string + exact createsTables list.
        assertThat(artifact.searchableText()).isEqualTo("alice 1 db/c.xml global_property");
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("global_property"));
    }

    @Test
    void multipleCreatedTableNamesArePreservedInOrderInBothFields() {
        // SETUP: a changeset creating two tables, "person" then "person_name".
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "bob", "2", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:a", "db.table:b"), List.of(4, 8),
                List.of("person", "person_name"), "gen-1");

        // VERIFY: ordered list + both names present in searchableText.
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("person", "person_name"));
        assertThat(artifact.searchableText()).isEqualTo("bob 2 db/c.xml person person_name");
    }

    @Test
    void noCreatedTableLeavesSearchableTextUnchangedAndCreatesTablesEmpty() {
        // SETUP: a changeset creating no table.
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "alice", "1", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: searchableText is exactly the 106 base (no trailing space, no empty token); empty list.
        assertThat(artifact.searchableText()).isEqualTo("alice 1 db/c.xml");
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of());
    }

    @Test
    void sameNameTwiceIsListedOnceInCreatesTablesAndSearchableText() {
        // SETUP: caller already de-duplicates in lock-step with createdTableIds; one id, one name.
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "bob", "3", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:p"), List.of(5), List.of("person"), "gen-1");

        // VERIFY: the name appears exactly once.
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("person"));
        assertThat(artifact.searchableText()).isEqualTo("bob 3 db/c.xml person");
    }

    @Test
    void quotedMixedCaseDisplayNameIsPreservedFaithfullyNotUppercased() {
        // SETUP: a quoted/mixed-case display name must be carried verbatim (D1 correctness case).
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "alice", "1", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:x"), List.of(9), List.of("Global_Property"), "gen-1");

        // VERIFY: faithful original case (NOT "GLOBAL_PROPERTY").
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("Global_Property"));
        assertThat(artifact.searchableText()).isEqualTo("alice 1 db/c.xml Global_Property");
    }

    @Test
    void createsTablesFieldIsImmutable() {
        // SETUP + ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                new ParsedChangelog.ParsedChangeSet("alice", "1", "db/c.xml", 3, List.of()),
                List.of("db.table:x"), List.of(9), new java.util.ArrayList<>(List.of("orders")), "gen-1");

        // VERIFY: the stored list is an immutable copy (defensive against caller mutation).
        @SuppressWarnings("unchecked")
        List<String> stored = (List<String>) artifact.fields()
                .get(LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stored.add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- Feature 144 US1: created-table names published as generic content tokens (FR-004) ----

    @Test
    void createdTableNamesArePublishedAsSearchContentTokensInOrderFaithfulCase() {
        // SETUP: a changeset creating two tables, faithful (mixed/quoted) display names.
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "bob", "2", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:a", "db.table:b"), List.of(4, 8),
                List.of("Global_Property", "person_name"), "gen-1");

        // VERIFY: the generic content-token key carries the created-table names verbatim, in order.
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("Global_Property", "person_name"));
    }

    @Test
    void noCreatedTableOmitsTheContentTokenKeyEntirely() {
        // SETUP: a changeset creating no table.
        ParsedChangelog.ParsedChangeSet changeSet = new ParsedChangelog.ParsedChangeSet(
                "alice", "1", "db/c.xml", 3, List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: the key is ABSENT (not an empty list) so no content token is indexed.
        assertThat(artifact.fields()).doesNotContainKey(SearchContentTokens.FIELD);
    }

    @Test
    void sameAuthorIdInDifferentFilesAreDistinctChangesets() {
        // SETUP
        ParsedChangelog.ParsedChangeSet a = new ParsedChangelog.ParsedChangeSet("a", "1", "x.xml", 1, List.of());
        ParsedChangelog.ParsedChangeSet b = new ParsedChangelog.ParsedChangeSet("a", "1", "y.xml", 1, List.of());

        // ACTION + VERIFY
        assertThat(LiquibaseChangesetArtifactFactory.changesetId(a))
                .isNotEqualTo(LiquibaseChangesetArtifactFactory.changesetId(b));
    }

    // ---- Feature 145 US1: referenced tables join the content-token UNION (created-first) (FR-003) ----

    /** Convenience: a changeSet carrying explicit referenced (not-created) table names. */
    private static ParsedChangelog.ParsedChangeSet changeSetWithReferenced(List<String> referenced) {
        return new ParsedChangelog.ParsedChangeSet("bob", "2", "db/c.xml", 3, List.of(), referenced);
    }

    @Test
    void contentTokenUnionIsCreatedFirstThenReferencedFirstAppearanceDeduped() {
        // SETUP: created [widget]; referenced [gadget, category]; union = created-first then referenced.
        ParsedChangelog.ParsedChangeSet changeSet =
                changeSetWithReferenced(List.of("gadget", "category"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");

        // VERIFY: exact ordered union.
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("widget", "gadget", "category"));
    }

    @Test
    void referencedOnlyChangesetPublishesReferencedTablesAsContentTokens() {
        // SETUP: a changeset that creates nothing but references two tables (e.g. addColumn + createIndex).
        ParsedChangelog.ParsedChangeSet changeSet =
                changeSetWithReferenced(List.of("widget", "gadget"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: content tokens are exactly the referenced names (no created names).
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("widget", "gadget"));
    }

    @Test
    void aTableCreatedAndReferencedAppearsOnceInUnionAndOnlyInCreates() {
        // SETUP: parser would already exclude a created table from referencedTables, but the factory also
        // de-dups against the published created names (display-vs-raw safety net).
        ParsedChangelog.ParsedChangeSet changeSet =
                changeSetWithReferenced(List.of("widget", "gadget"));

        // ACTION: widget is BOTH created and (defensively) present in referenced.
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");

        // VERIFY: widget appears once in the union; referencesTables excludes it.
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("widget", "gadget"));
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD, List.of("gadget"));
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("widget"));
    }

    @Test
    void columnNameIsNotAContentToken() {
        // FR-012: only TABLE references tokenize. The parser feeds only table names into referencedTables;
        // a column name (e.g. "email") is never present, so it cannot become a content token.
        ParsedChangelog.ParsedChangeSet changeSet = changeSetWithReferenced(List.of("widget"));

        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        @SuppressWarnings("unchecked")
        List<String> tokens = (List<String>) artifact.fields().get(SearchContentTokens.FIELD);
        assertThat(tokens).containsExactly("widget").doesNotContain("email");
    }

    // ---- Feature 145 US2: referencesTables auditable field, disjoint from createsTables (FR-007) ----

    @Test
    void referencesTablesFieldListsReferencedNotCreatedDisjointFromCreates() {
        // SETUP: created [widget]; referenced [gadget].
        ParsedChangelog.ParsedChangeSet changeSet = changeSetWithReferenced(List.of("gadget"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");

        // VERIFY: disjoint fields.
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("widget"));
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD, List.of("gadget"));
    }

    @Test
    void lookupTableNewTableIsAReferenceNotACreation() {
        // SETUP: a lookup-table change contributes BOTH existing + new as references; it creates nothing.
        ParsedChangelog.ParsedChangeSet changeSet =
                changeSetWithReferenced(List.of("lookup_tbl", "source_tbl"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: both in referencesTables, createsTables empty (FR-006 — new table is content-only).
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD, List.of("lookup_tbl", "source_tbl"));
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of());
    }

    @Test
    void duplicateReferencedAcrossChangeTypesIsListedOnce() {
        // SETUP: the parser already dedups; the factory keeps it idempotent (defensive dup in input).
        ParsedChangelog.ParsedChangeSet changeSet =
                new ParsedChangelog.ParsedChangeSet("bob", "2", "db/c.xml", 3, List.of(),
                        List.of("widget", "widget", "gadget"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: widget once, deterministic order.
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD, List.of("widget", "gadget"));
    }

    // ---- Feature 145 US3: negatives — no spurious token / field (FR-004/FR-005) ----

    @Test
    void noTableAtAllOmitsBothContentTokenAndReferencesTablesKeys() {
        // SETUP: no created tables, no referenced tables.
        ParsedChangelog.ParsedChangeSet changeSet =
                new ParsedChangelog.ParsedChangeSet("alice", "1", "db/c.xml", 3, List.of(), List.of());

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of(), List.of(), List.of(), "gen-1");

        // VERIFY: both keys ABSENT (not empty lists).
        assertThat(artifact.fields()).doesNotContainKey(SearchContentTokens.FIELD);
        assertThat(artifact.fields())
                .doesNotContainKey(LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD);
    }

    // ---- Feature 145 FR-013: referenced names are NOT appended to searchableText ----

    @Test
    void referencedTableNamesAreNotAppendedToSearchableText() {
        // SETUP: created [widget] (in searchableText), referenced [gadget] (must NOT be in searchableText).
        ParsedChangelog.ParsedChangeSet changeSet = changeSetWithReferenced(List.of("gadget"));

        // ACTION
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");

        // VERIFY: exact searchableText — created name present, referenced name absent.
        assertThat(artifact.searchableText()).isEqualTo("bob 2 db/c.xml widget");
    }

    // ---- Feature 145 SC-004: deterministic, byte-identical re-build ----

    @Test
    void rebuildingTheSameChangesetIsByteIdenticalIncludingTokenOrder() {
        // SETUP
        ParsedChangelog.ParsedChangeSet changeSet =
                changeSetWithReferenced(List.of("gadget", "category"));

        // ACTION: build twice.
        Artifact first = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");
        Artifact second = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:w"), List.of(4), List.of("widget"), "gen-1");

        // VERIFY: equal artifacts, identical token list AND order.
        assertThat(first).isEqualTo(second);
        assertThat(first.fields().get(SearchContentTokens.FIELD))
                .isEqualTo(List.of("widget", "gadget", "category"));
    }

    @Test
    void referencesTablesFieldIsImmutable() {
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                new ParsedChangelog.ParsedChangeSet("alice", "1", "db/c.xml", 3, List.of(),
                        new java.util.ArrayList<>(List.of("widget"))),
                List.of(), List.of(), List.of(), "gen-1");

        @SuppressWarnings("unchecked")
        List<String> stored = (List<String>) artifact.fields()
                .get(LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stored.add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
