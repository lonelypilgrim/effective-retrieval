package io.effective.retrieval.core.runtime.validate;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T006 — {@link ChangeType#parse} accepts the 4 wire tokens, rejects all else. */
class ChangeTypeTest {

    @Test
    void parsesEachWireToken() {
        assertThat(ChangeType.parse("rename")).contains(ChangeType.RENAME);
        assertThat(ChangeType.parse("delete")).contains(ChangeType.DELETE);
        assertThat(ChangeType.parse("signature-change")).contains(ChangeType.SIGNATURE_CHANGE);
        assertThat(ChangeType.parse("move")).contains(ChangeType.MOVE);
    }

    @Test
    void parseTrimsAndLowercases() {
        assertThat(ChangeType.parse("  RENAME ")).contains(ChangeType.RENAME);
        assertThat(ChangeType.parse("Signature-Change")).contains(ChangeType.SIGNATURE_CHANGE);
    }

    @Test
    void parseRejectsUnknownBlankNull() {
        assertThat(ChangeType.parse("refactor")).isEmpty();
        assertThat(ChangeType.parse("")).isEmpty();
        assertThat(ChangeType.parse("  ")).isEmpty();
        assertThat(ChangeType.parse(null)).isEmpty();
    }

    @Test
    void wireRoundTrips() {
        assertThat(ChangeType.SIGNATURE_CHANGE.wire()).isEqualTo("signature-change");
        for (ChangeType c : ChangeType.values()) {
            assertThat(ChangeType.parse(c.wire())).contains(c);
        }
    }
}
