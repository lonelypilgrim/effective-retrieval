package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T003): the {@link EdgeTypeDeclaration} compact-constructor contract — the SPI metadata
 * unit. Asserts blank/null name, null description, blank/null confidenceClass, and {@code version < 1}
 * are rejected with exact exception types, and a valid record round-trips its fields verbatim.
 */
class EdgeTypeDeclarationTest {

    @Test
    void acceptsAValidDeclarationAndRetainsFields() {
        EdgeTypeDeclaration d = new EdgeTypeDeclaration("calls", "a method call", "varies", 1);
        assertThat(d.name()).isEqualTo("calls");
        assertThat(d.description()).isEqualTo("a method call");
        assertThat(d.confidenceClass()).isEqualTo("varies");
        assertThat(d.version()).isEqualTo(1);
    }

    @Test
    void acceptsAnEmptyDescription() {
        EdgeTypeDeclaration d = new EdgeTypeDeclaration("calls", "", "varies", 1);
        assertThat(d.description()).isEmpty();
    }

    @Test
    void rejectsNullName() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration(null, "", "varies", 1))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsBlankName() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration("  ", "", "varies", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNullDescription() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration("calls", null, "varies", 1))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullConfidenceClass() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration("calls", "", null, 1))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsBlankConfidenceClass() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration("calls", "", "   ", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsVersionBelowOne() {
        assertThatThrownBy(() -> new EdgeTypeDeclaration("calls", "", "varies", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EdgeTypeDeclaration("calls", "", "varies", -3))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
