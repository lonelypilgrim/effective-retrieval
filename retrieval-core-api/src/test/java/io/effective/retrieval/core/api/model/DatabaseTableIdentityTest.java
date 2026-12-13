package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseTableIdentityTest {
    @Test
    void serializesFixedShapeWithMissingCatalog() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.of(
                DatabaseIdentifierComponent.missing(),
                DatabaseIdentifierComponent.unquoted("sales"),
                DatabaseIdentifierComponent.unquoted("orders"),
                "jpa.table");

        assertThat(identity.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(identity.legacyId()).isEqualTo("db.table:ORDERS");
        assertThat(identity.qualifierSource()).isEqualTo("jpa.table");
    }

    @Test
    void parsesCanonicalIdReversibly() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.of(
                DatabaseIdentifierComponent.unquoted("erp"),
                DatabaseIdentifierComponent.quoted("Sales"),
                DatabaseIdentifierComponent.quoted("Orders"),
                "hibernate.xml");

        DatabaseTableIdentity parsed = DatabaseTableIdentity.parse(identity.id(), "hibernate.xml");

        assertThat(parsed.id()).isEqualTo(identity.id());
        assertThat(parsed.catalog().original()).isEqualTo("ERP");
        assertThat(parsed.legacyId()).isEqualTo("db.table:Orders");
    }

    @Test
    void exportsInspectableFields() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.of(
                DatabaseIdentifierComponent.missing(),
                DatabaseIdentifierComponent.unquoted("sales"),
                DatabaseIdentifierComponent.quoted("Orders"),
                "sql.ddl");

        assertThat(identity.fields()).containsEntry("legacyId", "db.table:Orders")
                .containsEntry("tableOriginal", "Orders")
                .containsEntry("tableNormalized", "Orders")
                .containsEntry("tableQuoted", true)
                .containsEntry("schemaOriginal", "sales")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaQuoted", false)
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true)
                .containsEntry("qualifierSource", "sql.ddl");
    }

    @Test
    void rejectsMissingTableComponent() {
        assertThatThrownBy(() -> DatabaseTableIdentity.of(
                DatabaseIdentifierComponent.missing(),
                DatabaseIdentifierComponent.missing(),
                DatabaseIdentifierComponent.missing(),
                "sql.ddl"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table is required");
    }
}
