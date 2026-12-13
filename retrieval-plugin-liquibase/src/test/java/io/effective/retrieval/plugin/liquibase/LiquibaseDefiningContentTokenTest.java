package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 146 (T010/T012a): the Liquibase factory publishes the CREATED-table names under the generic
 * {@link SearchContentTokens#DEFINING_FIELD} (the defining subset), and doing so does NOT disturb the
 * 145 token union, the createsTables/referencesTables fields, or the {@code changeset.creates_table}
 * provenance link (FR-013).
 */
class LiquibaseDefiningContentTokenTest {

    private static ParsedChangelog.ParsedChangeSet changeSet(List<String> referenced) {
        return new ParsedChangelog.ParsedChangeSet("bob", "2", "db/c.xml", 3, List.of(), referenced);
    }

    @Test
    void createdTableNamesArePublishedAsDefiningTokensInOrder() {
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet(List.of("gadget")), List.of("db.table:p", "db.table:n"), List.of(4, 8),
                List.of("person", "person_name"), "gen-1");

        // DEFINING_FIELD = created names only, created-first order; gadget (referenced) excluded.
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.DEFINING_FIELD, List.of("person", "person_name"));
        // The 145 union still carries created-first then referenced.
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("person", "person_name", "gadget"));
    }

    @Test
    void referencedOnlyChangesetPublishesNoDefiningField() {
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet(List.of("widget", "gadget")), List.of(), List.of(), List.of(), "gen-1");

        // No created table ⇒ the defining key is ABSENT (not an empty list) — every CONTENT hit will be REFERENCES.
        assertThat(artifact.fields()).doesNotContainKey(SearchContentTokens.DEFINING_FIELD);
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.FIELD, List.of("widget", "gadget"));
    }

    @Test
    void definingTokensAreDedupedAndImmutableAndByteStable() {
        // Same created name twice in input → listed once; rebuild is byte-identical.
        Artifact first = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet(List.of()), List.of("db.table:p", "db.table:p2"), List.of(4, 8),
                new java.util.ArrayList<>(List.of("person", "person")), "gen-1");
        Artifact second = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet(List.of()), List.of("db.table:p", "db.table:p2"), List.of(4, 8),
                new java.util.ArrayList<>(List.of("person", "person")), "gen-1");

        assertThat(first.fields()).containsEntry(SearchContentTokens.DEFINING_FIELD, List.of("person"));
        assertThat(first.fields().get(SearchContentTokens.DEFINING_FIELD))
                .isEqualTo(second.fields().get(SearchContentTokens.DEFINING_FIELD));
        @SuppressWarnings("unchecked")
        List<String> stored = (List<String>) first.fields().get(SearchContentTokens.DEFINING_FIELD);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stored.add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void publishingDefiningFieldDoesNotChangeProvenanceLinksOrTableFields() {
        // FR-013: the createsTables/referencesTables fields and the creates_table link are unchanged.
        ParsedChangelog.ParsedCreateTable createTable =
                new ParsedChangelog.ParsedCreateTable("orders", null, null, 0, 9);
        String tableId = LiquibaseTableArtifactFactory.tableArtifact(createTable, "db/c.xml", "gen-1").id();
        ParsedChangelog.ParsedChangeSet cs = new ParsedChangelog.ParsedChangeSet(
                "bob", "42", "db/c.xml", 7, List.of(createTable), List.of("audit_log"));
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                cs, List.of(tableId), List.of(9), List.of("orders"), "gen-1");

        // Provenance link: still exactly one creates_table link to the createTable target.
        List<Link> links = LiquibaseChangesetArtifactFactory.createsTableLinks(artifact);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).type()).isEqualTo("changeset.creates_table");
        assertThat(links.get(0).targetId()).isEqualTo(tableId);
        // Table fields unchanged (createsTables = created only; referencesTables = referenced only).
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.CREATES_TABLES_FIELD, List.of("orders"));
        assertThat(artifact.fields()).containsEntry(
                LiquibaseChangesetArtifactFactory.REFERENCES_TABLES_FIELD, List.of("audit_log"));
        // Defining field = created only (the new, additive field).
        assertThat(artifact.fields()).containsEntry(
                SearchContentTokens.DEFINING_FIELD, List.of("orders"));
    }
}
