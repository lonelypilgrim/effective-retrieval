package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArtifactIdsDatabaseTableTest {
    @Test
    void databaseTableUsesFixedQualifiedIdentity() {
        assertThat(ArtifactIds.databaseTable("orders"))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
    }

    @Test
    void databaseTableUsesProvidedQualifiers() {
        assertThat(ArtifactIds.databaseTable("erp", "sales", "orders"))
                .isEqualTo("db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS");
    }

    @Test
    void legacyDatabaseTableRemainsExplicit() {
        assertThat(ArtifactIds.legacyDatabaseTable("orders")).isEqualTo("db.table:ORDERS");
    }
}
