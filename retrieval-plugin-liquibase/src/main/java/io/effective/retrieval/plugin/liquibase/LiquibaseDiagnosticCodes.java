package io.effective.retrieval.plugin.liquibase;

/** Feature 106: stable coded diagnostics owned by the {@code liquibase} plugin. */
final class LiquibaseDiagnosticCodes {
    static final String PRODUCER = "liquibase";

    /** A changelog failed to parse (schema-invalid / unparseable / external-entity); no artifacts for it. */
    static final String PARSE_FAILURE = "liquibase.parse_failure";

    /** A {@code <createTable>} with a blank/whitespace {@code tableName}; no db.table minted. */
    static final String BLANK_TABLE_NAME = "liquibase.blank_table_name";

    /**
     * Feature 108: a malformed {@code pluginSettings.liquibase.searchPath} setting / entry (non-list value,
     * non-string/blank entry, an entry that escapes the project root, or one that does not exist on disk).
     * Emitted once per run (aggregate) by the extractor; the offending entry is skipped and the valid subset
     * is still used (least-privilege; never throws, never aborts the run).
     */
    static final String MALFORMED_SETTINGS = "liquibase.malformed_settings";

    private LiquibaseDiagnosticCodes() {
    }
}
