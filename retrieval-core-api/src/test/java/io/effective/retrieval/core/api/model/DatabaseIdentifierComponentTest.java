package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseIdentifierComponentTest {
    @Test
    void encodesUnquotedIdentifiersWithNormalizedMatchingValue() {
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.unquoted(" Orders ");

        assertThat(component.original()).isEqualTo("Orders");
        assertThat(component.normalized()).isEqualTo("ORDERS");
        assertThat(component.encoded()).isEqualTo("u:ORDERS");
        assertThat(component.quoted()).isFalse();
        assertThat(component.isMissing()).isFalse();
    }

    @Test
    void encodesQuotedIdentifiersWithExactMatchingValue() {
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.quoted("SalesOrders");

        assertThat(component.original()).isEqualTo("SalesOrders");
        assertThat(component.normalized()).isEqualTo("SalesOrders");
        assertThat(component.encoded()).isEqualTo("q:SalesOrders");
        assertThat(component.quoted()).isTrue();
        assertThat(component.isMissing()).isFalse();
    }

    @Test
    void interpretsRawQuotedIdentifierSyntaxAsExactIdentifiers() {
        assertThat(DatabaseIdentifierComponent.fromRaw("\"SalesOrders\"").encoded()).isEqualTo("q:SalesOrders");
        assertThat(DatabaseIdentifierComponent.fromRaw("`SalesOrders`").encoded()).isEqualTo("q:SalesOrders");
        assertThat(DatabaseIdentifierComponent.fromRaw("[SalesOrders]").encoded()).isEqualTo("q:SalesOrders");
    }

    @Test
    void encodesMissingQualifierExplicitly() {
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.missing();

        assertThat(component.original()).isEmpty();
        assertThat(component.normalized()).isEmpty();
        assertThat(component.encoded()).isEqualTo("@missing");
        assertThat(component.isMissing()).isTrue();
    }

    @Test
    void escapesReservedDelimitersAndDecodesReversibly() {
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.quoted("A%B;C=D:E");

        assertThat(component.encoded()).isEqualTo("q:A%25B%3BC%3DD%3AE");
        assertThat(DatabaseIdentifierComponent.parse(component.encoded())).isEqualTo(component);
    }

    @Test
    void rejectsBlankKnownIdentifiers() {
        assertThatThrownBy(() -> DatabaseIdentifierComponent.unquoted(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identifier is required");
        assertThatThrownBy(() -> DatabaseIdentifierComponent.quoted(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identifier is required");
    }
}
