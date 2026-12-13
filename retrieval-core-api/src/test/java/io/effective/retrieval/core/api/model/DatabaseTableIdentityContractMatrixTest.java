package io.effective.retrieval.core.api.model;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseTableIdentityContractMatrixTest {
    @Test
    void unqualifiedIdentityUsesFixedShapeAndExplicitMissingQualifiers() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("orders", "sql.ddl");

        assertThat(identity.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
        assertThat(identity.legacyId()).isEqualTo("db.table:ORDERS");
        assertThat(identity.qualifiedName()).isEqualTo("orders");
        assertThat(identity.catalog().isMissing()).isTrue();
        assertThat(identity.schema().isMissing()).isTrue();
        assertThat(identity.table().isMissing()).isFalse();
        assertThat(identity.fields())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("tableOriginal", "orders")
                .containsEntry("tableNormalized", "ORDERS")
                .containsEntry("tableQuoted", false)
                .containsEntry("schemaMissing", true)
                .containsEntry("schemaQuoted", false)
                .containsEntry("catalogMissing", true)
                .containsEntry("catalogQuoted", false)
                .containsEntry("qualifierSource", "sql.ddl");
        assertThat(identity.fields()).doesNotContainKeys("schemaOriginal", "schemaNormalized",
                "catalogOriginal", "catalogNormalized");
    }

    @Test
    void schemaQualifiedIdentityKeepsCatalogMissingWithoutInventingDefaultCatalog() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "sales", "orders", "jpa.table");

        assertThat(identity.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(identity.qualifiedName()).isEqualTo("sales.orders");
        assertThat(identity.fields())
                .containsEntry("schemaOriginal", "sales")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaQuoted", false)
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true)
                .containsEntry("qualifierSource", "jpa.table");
        assertThat(identity.fields()).doesNotContainKeys("catalogOriginal", "catalogNormalized");
    }

    @Test
    void catalogAndSchemaQualifiedIdentityUsesAllKnownComponents() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("erp", "sales", "orders", "hibernate.xml");

        assertThat(identity.id()).isEqualTo("db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS");
        assertThat(identity.legacyId()).isEqualTo("db.table:ORDERS");
        assertThat(identity.qualifiedName()).isEqualTo("erp.sales.orders");
        assertThat(identity.fields())
                .containsEntry("catalogOriginal", "erp")
                .containsEntry("catalogNormalized", "ERP")
                .containsEntry("catalogQuoted", false)
                .containsEntry("catalogMissing", false)
                .containsEntry("schemaOriginal", "sales")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaQuoted", false)
                .containsEntry("schemaMissing", false);
    }

    @Test
    void quotedSchemaAndTablePreserveExactCaseInCanonicalIdAndLegacyId() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "\"Sales\"", "\"Orders\"", "sql.ddl");

        assertThat(identity.id()).isEqualTo("db.table:catalog=@missing;schema=q:Sales;table=q:Orders");
        assertThat(identity.legacyId()).isEqualTo("db.table:Orders");
        assertThat(identity.qualifiedName()).isEqualTo("Sales.Orders");
        assertThat(identity.fields())
                .containsEntry("schemaOriginal", "Sales")
                .containsEntry("schemaNormalized", "Sales")
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableOriginal", "Orders")
                .containsEntry("tableNormalized", "Orders")
                .containsEntry("tableQuoted", true);
    }

    @Test
    void bracketAndBacktickQuotesAreTreatedAsExactQuotedIdentifiers() {
        DatabaseTableIdentity bracketed = DatabaseTableIdentity.qualified(null, "[Sales]", "[Orders]", "mybatis.sql");
        DatabaseTableIdentity backticked = DatabaseTableIdentity.qualified("`erp`", "`Sales`", "`Orders`", "mybatis.sql");

        assertThat(bracketed.id()).isEqualTo("db.table:catalog=@missing;schema=q:Sales;table=q:Orders");
        assertThat(bracketed.fields())
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true);
        assertThat(backticked.id()).isEqualTo("db.table:catalog=q:erp;schema=q:Sales;table=q:Orders");
        assertThat(backticked.fields())
                .containsEntry("catalogQuoted", true)
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true);
    }

    @Test
    void reservedDelimitersAreEscapedBeforeKeyValueParsing() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("er:p", "sa=les", "or;ders%2026", "fixture");

        assertThat(identity.id()).isEqualTo(
                "db.table:catalog=u:ER%3AP;schema=u:SA%3DLES;table=u:OR%3BDERS%252026");
        DatabaseTableIdentity parsed = DatabaseTableIdentity.parse(identity.id(), "fixture");

        assertThat(parsed.id()).isEqualTo(identity.id());
        assertThat(parsed.fields())
                .containsEntry("catalogOriginal", "ER:P")
                .containsEntry("schemaOriginal", "SA=LES")
                .containsEntry("tableOriginal", "OR;DERS%2026");
    }

    @Test
    void parsingPreservesMissingAndQuotedComponentSemantics() {
        DatabaseTableIdentity parsed = DatabaseTableIdentity.parse(
                "db.table:catalog=@missing;schema=q:Sales;table=q:Orders", "parsed");

        assertThat(parsed.catalog().isMissing()).isTrue();
        assertThat(parsed.schema().quoted()).isTrue();
        assertThat(parsed.table().quoted()).isTrue();
        assertThat(parsed.legacyId()).isEqualTo("db.table:Orders");
        assertThat(parsed.fields())
                .containsEntry("schemaOriginal", "Sales")
                .containsEntry("tableOriginal", "Orders")
                .containsEntry("qualifierSource", "parsed");
    }

    @Test
    void parserRejectsLegacyIdsAndVariableDepthIds() {
        assertThatThrownBy(() -> DatabaseTableIdentity.parse("db.table:ORDERS", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("catalog, schema, and table");
        assertThatThrownBy(() -> DatabaseTableIdentity.parse("db.table:schema=u:SALES;table=u:ORDERS", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("catalog, schema, and table");
        assertThatThrownBy(() -> DatabaseTableIdentity.parse(
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS;extra=u:X", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("catalog, schema, and table");
    }

    @Test
    void parserRejectsWrongComponentOrderAndMissingTable() {
        assertThatThrownBy(() -> DatabaseTableIdentity.parse(
                "db.table:schema=u:SALES;catalog=@missing;table=u:ORDERS", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("catalog=");
        assertThatThrownBy(() -> DatabaseTableIdentity.parse(
                "db.table:catalog=@missing;schema=@missing;table=@missing", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table is required");
    }

    @Test
    void parseRejectsInvalidPercentEscapesRatherThanMisreadingIdentifiers() {
        assertThatThrownBy(() -> DatabaseTableIdentity.parse(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS%2", "test"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid percent escape");
        assertThatThrownBy(() -> DatabaseTableIdentity.parse(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS%ZZ", "test"))
                .isInstanceOf(NumberFormatException.class);
    }

    @Test
    void fieldMapIsImmutableAndContainsOnlyPublicContractFields() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "sales", "orders", "jpa.table");
        Map<String, Object> fields = identity.fields();

        assertThat(fields.keySet()).containsExactlyInAnyOrder(
                "legacyId",
                "tableOriginal",
                "tableNormalized",
                "tableQuoted",
                "schemaOriginal",
                "schemaNormalized",
                "schemaQuoted",
                "schemaMissing",
                "catalogQuoted",
                "catalogMissing",
                "qualifierSource");
        assertThatThrownBy(() -> fields.put("schemaOriginal", "ARCHIVE"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void nullOrBlankQualifierSourceFallsBackToExplicitMissingSource() {
        DatabaseTableIdentity nullSource = DatabaseTableIdentity.unqualified("orders", null);
        DatabaseTableIdentity blankSource = DatabaseTableIdentity.unqualified("orders", "  ");

        assertThat(nullSource.qualifierSource()).isEqualTo("missing");
        assertThat(nullSource.fields()).containsEntry("qualifierSource", "missing");
        assertThat(blankSource.qualifierSource()).isEqualTo("missing");
        assertThat(blankSource.fields()).containsEntry("qualifierSource", "missing");
    }
}
