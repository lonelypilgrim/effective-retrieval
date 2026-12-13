package io.effective.retrieval.core.api.model;

public final class DatabaseTableDiagnosticCodes {
    public static final String QUALIFIER_MISSING = "db.table.qualifier_missing";
    public static final String LEGACY_RESOLVED = "db.table.legacy_resolved";
    public static final String LEGACY_AMBIGUOUS = "db.table.legacy_ambiguous";
    public static final String UNSUPPORTED_QUALIFIER = "db.table.unsupported_qualifier";

    private DatabaseTableDiagnosticCodes() {
    }
}
