package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 146: validation + accessors of the {@link ContentMatchEvidence} value record. */
class ContentMatchEvidenceTest {

    @Test
    void storesRoleAndTrimmedMatchedTable() {
        ContentMatchEvidence ev = new ContentMatchEvidence(ContentMatchRole.DEFINES, "  concept_class  ");
        assertThat(ev.role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(ev.matchedTable()).isEqualTo("concept_class");
    }

    @Test
    void rejectsNullRole() {
        assertThatThrownBy(() -> new ContentMatchEvidence(null, "widget"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("role");
    }

    @Test
    void rejectsNullMatchedTable() {
        assertThatThrownBy(() -> new ContentMatchEvidence(ContentMatchRole.REFERENCES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("matchedTable");
    }

    @Test
    void rejectsBlankMatchedTable() {
        assertThatThrownBy(() -> new ContentMatchEvidence(ContentMatchRole.REFERENCES, "   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("matchedTable");
    }
}
