package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-028/FR-029/FR-030) — the dedup ref-table: identical source locations get ONE record +
 * one stable {@code ev-<n>} id; distinct locations get distinct ids in first-encounter order; snippet is
 * dropped by default and retained only when enabled.
 */
class EvidenceRefTableTest {

    private static Evidence ev(String path, int start, int end, String reason, Confidence conf, String snippet) {
        return new Evidence("java-source", path, start, end, snippet, reason, conf);
    }

    @Test
    void identicalLocationInternsOnceWithAStableId() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        String a = table.intern("art:1", ev("src/A.java", 1, 5, "decl", Confidence.EXACT, "code"));
        String b = table.intern("art:1", ev("src/A.java", 1, 5, "decl", Confidence.EXACT, "code"));
        assertThat(a).isEqualTo("ev-1");
        assertThat(b).isEqualTo("ev-1");
        assertThat(table.records()).hasSize(1);
    }

    @Test
    void distinctLocationsGetSequentialIds() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        String a = table.intern("art:1", ev("src/A.java", 1, 5, "decl", Confidence.EXACT, null));
        String b = table.intern("art:2", ev("src/B.java", 2, 9, "link", Confidence.INFERRED, null));
        assertThat(a).isEqualTo("ev-1");
        assertThat(b).isEqualTo("ev-2");
        assertThat(table.records()).hasSize(2);
        assertThat(table.records().get(0).id()).isEqualTo("ev-1");
        assertThat(table.records().get(1).confidence()).isEqualTo("INFERRED");
    }

    @Test
    void snippetIsOmittedByDefaultAndRetainedWhenEnabled() {
        EvidenceRefTable off = new EvidenceRefTable(false);
        off.intern("art:1", ev("src/A.java", 1, 5, "decl", Confidence.EXACT, "secret-code"));
        assertThat(off.records().get(0).snippet()).isNull();

        EvidenceRefTable on = new EvidenceRefTable(true);
        on.intern("art:1", ev("src/A.java", 1, 5, "decl", Confidence.EXACT, "secret-code"));
        assertThat(on.records().get(0).snippet()).isEqualTo("secret-code");
    }

    @Test
    void recordCarriesProjectRelativePathAndLines() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        table.intern("art:1", ev("src/A.java", 3, 7, "decl", Confidence.EXACT, null));
        EvidenceRecord r = table.records().get(0);
        assertThat(r.sourcePath()).isEqualTo("src/A.java");
        assertThat(r.lineStart()).isEqualTo(3);
        assertThat(r.lineEnd()).isEqualTo(7);
        assertThat(r.producer()).isEqualTo("java-source");
        assertThat(r.artifactId()).isEqualTo("art:1");
    }

    @Test
    void nullEvidenceReturnsNullRef() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        assertThat(table.intern("art:1", null)).isNull();
        assertThat(table.records()).isEmpty();
    }
}
