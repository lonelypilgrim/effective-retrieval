package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlSchemaExtractionResultTest {

    private static final Artifact ARTIFACT = new Artifact(
            "db.table:catalog=@missing;schema=@missing;table=u:customer",
            "db.table", "root", "customer", "customer", "Database table customer",
            "CREATE TABLE customer (id INT);", "db/customer.sql", Map.of(),
            "sql-schema", "artifacts-1",
            List.of(new Evidence("sql-schema", "db/customer.sql", 1, 1,
                    "CREATE TABLE customer (id INT);", "DDL table declaration", Confidence.EXACT)));

    private static final Diagnostic DIAG = new Diagnostic(
            "sql-schema.no_roots_match", DiagnosticSeverity.WARN,
            "No configured sql-schema roots match an existing directory",
            List.of(), "retrieval-profile.yml", List.of(),
            "Add a roots entry to pluginSettings.sql-schema...",
            "artifacts-1", "sql-schema");

    @Test
    void nullArtifacts_normalizesToEmpty() {
        SqlSchemaExtractionResult result = new SqlSchemaExtractionResult(null, List.of(), 0);

        assertThat(result.artifacts()).isEmpty();
    }

    @Test
    void nullDiagnostics_normalizesToEmpty() {
        SqlSchemaExtractionResult result = new SqlSchemaExtractionResult(List.of(), null, 0);

        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void negativeCapHits_throws() {
        assertThatThrownBy(() -> new SqlSchemaExtractionResult(List.of(), List.of(), -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ownerPatternCapHits must be >= 0");
    }

    @Test
    void zeroCapHits_isAcceptedAsDefault() {
        SqlSchemaExtractionResult result = new SqlSchemaExtractionResult(List.of(), List.of(), 0);

        assertThat(result.ownerPatternCapHits()).isZero();
    }

    @Test
    void returnedListsAreImmutable() {
        SqlSchemaExtractionResult result =
                new SqlSchemaExtractionResult(List.of(ARTIFACT), List.of(DIAG), 0);

        assertThatThrownBy(() -> result.artifacts().add(ARTIFACT))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.diagnostics().add(DIAG))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void equalityByValue() {
        SqlSchemaExtractionResult a =
                new SqlSchemaExtractionResult(List.of(ARTIFACT), List.of(DIAG), 7);
        SqlSchemaExtractionResult b =
                new SqlSchemaExtractionResult(List.of(ARTIFACT), List.of(DIAG), 7);
        SqlSchemaExtractionResult differentHits =
                new SqlSchemaExtractionResult(List.of(ARTIFACT), List.of(DIAG), 8);

        assertThat(a).isEqualTo(b);
        assertThat(a).isNotEqualTo(differentHits);
    }
}
