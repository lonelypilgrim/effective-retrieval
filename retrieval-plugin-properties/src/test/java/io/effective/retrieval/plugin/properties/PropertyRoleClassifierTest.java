package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 290 (T002/AC-001–AC-005/AC-012) — the bulk of the test LOC for the {@code role}
 * provenance sub-typing feature. Each case is a distinct exact-label assertion over the pure
 * {@link PropertyRoleClassifier#classify(String, String, String)} matrix: SQL-first precedence,
 * the generic (framework-agnostic) i18n signal, the runtime-config default, the FR-013 directory-
 * segment negative control, the FR-014/FR-015 accepted-limitation controls, and null/blank/redacted
 * edges. Classification never throws and never fabricates (INV-1).
 */
class PropertyRoleClassifierTest {

    // ---- sql-statement (AC-001/AC-004, priority 1) ----

    @Test
    void selectValueClassifiesAsSqlStatement() {
        assertThat(PropertyRoleClassifier.classify("db.query", "app.properties",
                "SELECT id FROM CMS_RESOURCES")).isEqualTo("sql-statement");
    }

    @Test
    void insertValueClassifiesAsSqlStatement() {
        assertThat(PropertyRoleClassifier.classify("db.log", "app.properties",
                "INSERT INTO CMS_LOG (id) VALUES (1)")).isEqualTo("sql-statement");
    }

    @Test
    void ddlCreateTableValueClassifiesAsSqlStatement() {
        assertThat(PropertyRoleClassifier.classify("db.schema", "app.properties",
                "CREATE TABLE CMS_USERS (id INT)")).isEqualTo("sql-statement");
    }

    @Test
    void commentThenSelectStillClassifiesAsSqlStatement() {
        assertThat(PropertyRoleClassifier.classify("db.query", "app.properties",
                "/* c */ SELECT 1")).isEqualTo("sql-statement");
    }

    // ---- message-bundle (AC-002/AC-003) ----

    @Test
    void constantCaseKeyClassifiesAsMessageBundle() {
        assertThat(PropertyRoleClassifier.classify("GUI_TITLE_HELP", "workplace.properties", "Help"))
                .isEqualTo("message-bundle");
    }

    @Test
    void localeSuffixedFileClassifiesAsMessageBundle() {
        assertThat(PropertyRoleClassifier.classify("some.label", "messages_en_US.properties", "Bonjour"))
                .isEqualTo("message-bundle");
    }

    @Test
    void i18nFilenameBaseClassifiesAsMessageBundle() {
        assertThat(PropertyRoleClassifier.classify("some.label", "messages.properties", "Hello"))
                .isEqualTo("message-bundle");
    }

    @Test
    void messageValueMentioningSqlButNotVerbLeadingIsNotSqlStatement() {
        // "The SQL query failed" does not word-lead with a DML/DDL verb — looksLikeSql is false — so
        // the CONSTANT_CASE key signal wins message-bundle, NOT sql-statement.
        assertThat(PropertyRoleClassifier.classify("ERROR_SQL_FAILED", "app.properties",
                "The SQL query failed")).isEqualTo("message-bundle");
    }

    // ---- runtime-config (AC-005, default) ----

    @Test
    void dottedRuntimeUrlKeyClassifiesAsRuntimeConfig() {
        assertThat(PropertyRoleClassifier.classify("db.url", "app.properties",
                "jdbc:mariadb://h/db")).isEqualTo("runtime-config");
    }

    @Test
    void dottedRuntimeDialectKeyClassifiesAsRuntimeConfig() {
        assertThat(PropertyRoleClassifier.classify("hibernate.dialect", "app.properties",
                "org.hibernate.dialect.MariaDBDialect")).isEqualTo("runtime-config");
    }

    @Test
    void sqlishKeyWithNonSqlValueClassifiesAsRuntimeConfig() {
        // The KEY looks SQL-related but the (scrubbed) VALUE does not word-lead a DML/DDL verb —
        // classification is value-driven for sql-statement, not key-driven.
        assertThat(PropertyRoleClassifier.classify("sql.dialect", "app.properties", "postgres"))
                .isEqualTo("runtime-config");
    }

    // ---- SQL-first precedence conflict (AC-004) ----

    @Test
    void sqlValueUnderConstantCaseKeyStillClassifiesAsSqlStatementNotMessageBundle() {
        assertThat(PropertyRoleClassifier.classify("GUI_SQLCONSOLE_QUERY_0", "workplace.properties",
                "SELECT id FROM CMS_RESOURCES")).isEqualTo("sql-statement");
    }

    // ---- FR-013 negative control: directory segment must NOT participate ----

    @Test
    void resourcesDirectorySegmentDoesNotTriggerMessageBundle() {
        // "resources" appears as a DIRECTORY segment here, not the filename base ("app"); the file is
        // not locale-suffixed and the key is lowercase-dotted (not CONSTANT_CASE) — runtime-config.
        assertThat(PropertyRoleClassifier.classify("app.setting", "src/main/resources/app.properties",
                "plainvalue")).isEqualTo("runtime-config");
    }

    // ---- Accepted-limitation controls (pinned, not bugs) ----

    @Test
    void verbLeadingProseUnderGuiKeyIsAcceptedFalsePositiveSqlStatement() {
        // FR-014: "Select a file from the menu" word-leads with SELECT — looksLikeSql is (deliberately)
        // shape-only, so this is an accepted false positive, pinned here as a control, not a bug.
        assertThat(PropertyRoleClassifier.classify("GUI_MENU_HINT_0", "workplace.properties",
                "Select a file from the menu")).isEqualTo("sql-statement");
    }

    @Test
    void constantCaseRuntimeKeyIsAcceptedMessageBundleImprecision() {
        // FR-015: a CONSTANT_CASE runtime key still trips the i18n KEY-shape signal — accepted
        // imprecision, pinned here as a control, not a bug.
        assertThat(PropertyRoleClassifier.classify("DB_URL", "app.properties", "jdbc:mariadb://h/db"))
                .isEqualTo("message-bundle");
    }

    // ---- Edges: empty / redacted / null value; never throws ----

    @Test
    void emptyValueClassifiesAsRuntimeConfig() {
        assertThat(PropertyRoleClassifier.classify("some.key", "app.properties", ""))
                .isEqualTo("runtime-config");
    }

    @Test
    void redactedValueClassifiesAsRuntimeConfig() {
        assertThat(PropertyRoleClassifier.classify("db.password", "app.properties", "[REDACTED]"))
                .isEqualTo("runtime-config");
    }

    @Test
    void nullValueClassifiesAsRuntimeConfigWithoutThrowing() {
        assertThat(PropertyRoleClassifier.classify("some.key", "app.properties", null))
                .isEqualTo("runtime-config");
    }

    @Test
    void nullKeyAndRelativePathDoNotThrow() {
        assertThat(PropertyRoleClassifier.classify(null, null, "SELECT 1 FROM T"))
                .isEqualTo("sql-statement");
        assertThat(PropertyRoleClassifier.classify(null, null, "plain"))
                .isEqualTo("runtime-config");
    }
}
