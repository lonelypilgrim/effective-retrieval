package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseTableDiagnosticCodesTest {
    @Test
    void definesClosedDatabaseTableDiagnostics() {
        assertThat(DatabaseTableDiagnosticCodes.QUALIFIER_MISSING).isEqualTo("db.table.qualifier_missing");
        assertThat(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED).isEqualTo("db.table.legacy_resolved");
        assertThat(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS).isEqualTo("db.table.legacy_ambiguous");
        assertThat(DatabaseTableDiagnosticCodes.UNSUPPORTED_QUALIFIER).isEqualTo("db.table.unsupported_qualifier");

        assertThat(NamespacedName.requireValid(DatabaseTableDiagnosticCodes.QUALIFIER_MISSING, "code"))
                .isEqualTo(DatabaseTableDiagnosticCodes.QUALIFIER_MISSING);
    }
}
