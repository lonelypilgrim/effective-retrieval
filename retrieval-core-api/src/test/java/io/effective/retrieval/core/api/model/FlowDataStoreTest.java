package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowDataStoreTest {

    @Test
    void storesFieldsAndTrims() {
        FlowDataStore ds = new FlowDataStore("  db.table:T  ", "  T  ", " db.table ", "both");
        assertThat(ds.artifactId()).isEqualTo("db.table:T");
        assertThat(ds.kind()).isEqualTo("db.table");
        assertThat(ds.name()).isEqualTo("T");
        assertThat(ds.accessMode()).isEqualTo("both");
    }

    @Test
    void nullNameNormalizesToEmptyAndAccessModeMayBeNull() {
        FlowDataStore ds = new FlowDataStore("db.table:T", null, "db.table", null);
        assertThat(ds.name()).isEmpty();
        assertThat(ds.accessMode()).isNull();
    }

    @Test
    void rejectsBlankArtifactId() {
        assertThatThrownBy(() -> new FlowDataStore(" ", "T", "db.table", "read"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactId");
    }

    @Test
    void rejectsBlankKind() {
        assertThatThrownBy(() -> new FlowDataStore("db.table:T", "T", " ", "read"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kind");
    }
}
