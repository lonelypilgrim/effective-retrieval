package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaConfigTest {

    @TempDir
    Path projectRoot;

    private final List<Diagnostic> sink = new ArrayList<>();
    private final Consumer<Diagnostic> add = sink::add;

    @Test
    void defaultsAppliedWhenNoSettingsKeyPresent() {
        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(Map.of(), projectRoot, add);

        assertThat(config).isEqualTo(SqlSchemaConfig.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void defaultsAppliedWhenSqlSchemaValueIsNull() {
        Map<String, Object> settings = mapWithNull("sql-schema");

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config).isEqualTo(SqlSchemaConfig.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void nonMapTopLevelSqlSchemaValueIsMalformed() {
        Map<String, Object> settings = Map.of("sql-schema", "db");

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config).isEqualTo(SqlSchemaConfig.DEFAULT);
        assertThat(sink).hasSize(1);
        assertWarn(sink.get(0), "sql-schema", "String", "Map",
                SqlSchemaDiagnosticCodes.SQL_SCHEMA_TOP_RECOVERY_HINT);
    }

    @Test
    void rootsWrongTypeProducesMalformedDiagnosticAndDefault() {
        Map<String, Object> settings = nested("roots", "db");

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).isEqualTo(List.of("db"));
        assertThat(sink).hasSize(1);
        assertWarn(sink.get(0), "roots", "String", "List<String>",
                SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT);
    }

    @Test
    void rootsPathTraversalRejectsEntireList() {
        Map<String, Object> settings = nested("roots", List.of("../etc", "db"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).isEqualTo(List.of("db"));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT);
        assertThat(d.message()).contains("roots").contains("../etc");
    }

    @Test
    void rootsEmptyListIsMalformed() {
        Map<String, Object> settings = nested("roots", List.of());

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).isEqualTo(List.of("db"));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT);
        assertThat(d.message()).contains("roots").containsIgnoringCase("empty");
    }

    @Test
    void rootsNullElementIsMalformedForRootsKey() {
        Map<String, Object> settings = nested("roots", Arrays.asList("db", null));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).isEqualTo(List.of("db"));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT);
        assertThat(d.message()).contains("roots").containsIgnoringCase("non-string");
    }

    @Test
    void extensionsWrongTypeIsMalformed() {
        Map<String, Object> settings = nested("extensions", 5);

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.extensions()).isEqualTo(List.of(".sql"));
        assertThat(sink).hasSize(1);
        assertWarn(sink.get(0), "extensions", "Integer", "List<String>",
                SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT);
    }

    @Test
    void extensionsEmptyListIsMalformed() {
        Map<String, Object> settings = nested("extensions", List.of());

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.extensions()).isEqualTo(List.of(".sql"));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT);
        assertThat(d.message()).contains("extensions").containsIgnoringCase("empty");
    }

    @Test
    void extensionsMissingLeadingDotIsMalformed() {
        Map<String, Object> settings = nested("extensions", List.of("sql"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.extensions()).isEqualTo(List.of(".sql"));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT);
        assertThat(d.message()).contains("extensions").contains("sql");
    }

    @Test
    void extensionsCaseInsensitiveAccepted() {
        Map<String, Object> settings = nested("extensions", List.of(".SQL"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.extensions()).isEqualTo(List.of(".sql"));
        assertThat(sink).isEmpty();
    }

    @Test
    void excludePatternsWrongTypeIsMalformed() {
        Map<String, Object> settings = nested("excludePatterns", "**/seed-*.sql");

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.excludePatterns()).isEmpty();
        assertThat(sink).hasSize(1);
        assertWarn(sink.get(0), "excludePatterns", "String", "List<String>",
                SqlSchemaDiagnosticCodes.EXCLUDE_PATTERNS_RECOVERY_HINT);
    }

    @Test
    void excludePatternsInvalidGlobIsMalformed() {
        Map<String, Object> settings = nested("excludePatterns", List.of("[unclosed"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.excludePatterns()).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.EXCLUDE_PATTERNS_RECOVERY_HINT);
        assertThat(d.message()).contains("excludePatterns").contains("[unclosed");
    }

    @Test
    void ownerVariablePatternWrongTypeIsMalformed() {
        Map<String, Object> settings = nested("ownerVariablePattern", List.of("a"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.ownerVariablePattern()).isNull();
        assertThat(sink).hasSize(1);
        assertWarn(sink.get(0), "ownerVariablePattern", "List", "String",
                SqlSchemaDiagnosticCodes.OWNER_VARIABLE_PATTERN_RECOVERY_HINT);
    }

    @Test
    void ownerVariablePatternUncompilableRegexIsMalformed() {
        Map<String, Object> settings = nested("ownerVariablePattern", "[unclosed");

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.ownerVariablePattern()).isNull();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertDiagnosticBase(d, SqlSchemaDiagnosticCodes.OWNER_VARIABLE_PATTERN_RECOVERY_HINT);
        assertThat(d.message()).contains("ownerVariablePattern").contains("[unclosed");
    }

    @Test
    void multipleMalformedKeysEachProduceOneDiagnostic_wellFormedStillApply() {
        Map<String, Object> inner = new HashMap<>();
        inner.put("roots", "db");
        inner.put("extensions", List.of());
        inner.put("excludePatterns", List.of("**/seed-*.sql"));
        Map<String, Object> settings = Map.of("sql-schema", inner);

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).isEqualTo(List.of("db"));
        assertThat(config.extensions()).isEqualTo(List.of(".sql"));
        assertThat(config.excludePatterns()).containsExactly("**/seed-*.sql");
        assertThat(sink).hasSize(2);
        assertThat(sink).allSatisfy(d -> {
            assertThat(d.code()).isEqualTo(SqlSchemaDiagnosticCodes.MALFORMED_SETTINGS);
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo(SqlSchemaDiagnosticCodes.PRODUCER);
        });
        List<String> messages = sink.stream().map(Diagnostic::message).toList();
        assertThat(messages).anyMatch(m -> m.contains("roots"));
        assertThat(messages).anyMatch(m -> m.contains("extensions"));
    }

    @Test
    void excludePatternsEmptyList_isAcceptedSilently() {
        // FR-008 asymmetry: empty roots/extensions are malformed, but empty
        // excludePatterns is the default — operators writing an explicit empty
        // list should not see a diagnostic.
        Map<String, Object> settings = nested("excludePatterns", List.of());

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.excludePatterns()).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void allFourKeysWellFormed_returnsFullyConfiguredAndNoDiagnostic() {
        HashMap<String, Object> inner = new HashMap<>();
        inner.put("roots", List.of("database/schema"));
        inner.put("extensions", List.of(".sql", ".ddl"));
        inner.put("excludePatterns", List.of("**/seed-*.sql"));
        inner.put("ownerVariablePattern", "\\$\\{[^}]+\\}\\.");
        Map<String, Object> settings = Map.of("sql-schema", inner);

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).containsExactly("database/schema");
        assertThat(config.extensions()).containsExactly(".sql", ".ddl");
        assertThat(config.excludePatterns()).containsExactly("**/seed-*.sql");
        assertThat(config.ownerVariablePattern()).isNotNull();
        assertThat(config.ownerVariablePattern().pattern()).isEqualTo("\\$\\{[^}]+\\}\\.");
        assertThat(sink).isEmpty();
    }

    @Test
    void rootsDuplicateEntriesAcceptedAsConfigured() {
        Map<String, Object> settings = nested("roots", List.of("db", "db", "db/v1"));

        SqlSchemaConfig config = SqlSchemaConfig.fromSettings(settings, projectRoot, add);

        assertThat(config.roots()).containsExactly("db", "db", "db/v1");
        assertThat(sink).isEmpty();
    }

    private Map<String, Object> nested(String key, Object value) {
        Map<String, Object> inner = new HashMap<>();
        inner.put(key, value);
        Map<String, Object> outer = new HashMap<>();
        outer.put("sql-schema", inner);
        return outer;
    }

    private Map<String, Object> mapWithNull(String key) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, null);
        return m;
    }

    private void assertDiagnosticBase(Diagnostic d, String expectedHint) {
        assertThat(d.code()).isEqualTo(SqlSchemaDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo(SqlSchemaDiagnosticCodes.PRODUCER);
        assertThat(d.sourceLocation()).isEqualTo(SqlSchemaDiagnosticCodes.SETTINGS_SOURCE_LOCATION);
        assertThat(d.recommendedAction()).isEqualTo(expectedHint);
    }

    private void assertWarn(Diagnostic d, String keyName, String actualTypeContains,
                            String expectedTypeContains, String expectedHint) {
        assertDiagnosticBase(d, expectedHint);
        assertThat(d.message()).contains(keyName).contains(actualTypeContains).contains(expectedTypeContains);
    }
}
