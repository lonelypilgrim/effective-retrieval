package io.effective.retrieval.plugin.sql;

final class SqlSchemaDiagnosticCodes {
    static final String PRODUCER = "sql-schema";
    static final String SETTINGS_KEY = "sql-schema";
    static final String GENERATION_ID = "artifacts-1";
    static final String SETTINGS_SOURCE_LOCATION = "retrieval-profile.yml";

    static final String NO_ROOTS_MATCH = "sql-schema.no_roots_match";
    static final String MALFORMED_SETTINGS = "sql-schema.malformed_settings";

    static final String NO_ROOTS_MATCH_RECOVERY_HINT =
            "Add a roots entry to pluginSettings.sql-schema in retrieval-profile.yml that points to an existing directory under the project root.";

    static final String ROOTS_RECOVERY_HINT =
            "Set roots to a YAML list of project-root-relative paths, e.g., roots: [\"db\", \"database/schema\"].";
    static final String EXTENSIONS_RECOVERY_HINT =
            "Set extensions to a YAML list of file extensions beginning with '.', e.g., extensions: [\".sql\", \".ddl\"].";
    static final String EXCLUDE_PATTERNS_RECOVERY_HINT =
            "Set excludePatterns to a YAML list of glob patterns, e.g., excludePatterns: [\"**/seed-*.sql\"].";
    static final String OWNER_VARIABLE_PATTERN_RECOVERY_HINT =
            "Set ownerVariablePattern to a string compiling as a Java regular expression, e.g., ownerVariablePattern: \"\\\\$\\\\{[^}]+\\\\}\\\\.\".";
    static final String SQL_SCHEMA_TOP_RECOVERY_HINT =
            "Set sql-schema to a YAML mapping with keys roots / extensions / excludePatterns / ownerVariablePattern.";

    private SqlSchemaDiagnosticCodes() {
    }
}
