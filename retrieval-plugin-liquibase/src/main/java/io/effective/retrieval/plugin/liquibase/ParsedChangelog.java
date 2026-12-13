package io.effective.retrieval.plugin.liquibase;

import java.util.List;

/**
 * Feature 106: the immutable, library-agnostic model the Liquibase plugin extracts from a parsed
 * changelog. Kept deliberately small (only what v1 materializes) so the rest of the plugin never touches
 * Liquibase API types and so Option B (a scoped custom parser) could populate the same model if Option A
 * were ever abandoned.
 */
record ParsedChangelog(List<ParsedChangeSet> changeSets) {
    ParsedChangelog {
        changeSets = List.copyOf(changeSets);
    }

    /**
     * A Liquibase {@code <changeSet>}; {@code file} is the project-root-relative defining changelog.
     *
     * <p>Feature 145: {@code referencedTables} carries the table names this changeSet REFERENCES through
     * non-{@code <createTable>} change accessors (addColumn, FK, rename, index, data, lookup-table, …),
     * with the created tables removed, de-duplicated on first appearance, in change-iteration × accessor
     * order. It feeds the content-token + {@code referencesTables} search surfaces ONLY — never a
     * {@code changeset.creates_table} link or a {@code db.table} artifact (those stay {@code <createTable>}
     * -only). Library-agnostic (the reflection lives in the parser, not here).
     */
    record ParsedChangeSet(
            String author,
            String id,
            String file,
            int line,
            List<ParsedCreateTable> createTables,
            List<String> referencedTables
    ) {
        ParsedChangeSet {
            createTables = List.copyOf(createTables);
            referencedTables = List.copyOf(referencedTables);
        }

        /** 106/108 convenience: a changeSet with no referenced tables (back-compat for prior call sites). */
        ParsedChangeSet(String author, String id, String file, int line,
                List<ParsedCreateTable> createTables) {
            this(author, id, file, line, createTables, List.of());
        }
    }

    /** A Liquibase {@code <createTable>}; {@code line} is 1-based within {@link ParsedChangeSet#file()}. */
    record ParsedCreateTable(
            String tableName,
            String schemaName,
            String catalogName,
            int columnCount,
            int line
    ) {
    }
}
