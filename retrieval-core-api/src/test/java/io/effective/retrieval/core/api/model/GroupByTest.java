package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 407 (FR-001, research R2): the {@code groupBy} vocabulary rejects what it does not know. */
class GroupByTest {

    @Test
    void absentOrBlankResolvesToTheFlatPage() {
        assertThat(GroupBy.parse(null)).isEqualTo(GroupBy.NONE);
        assertThat(GroupBy.parse("")).isEqualTo(GroupBy.NONE);
        assertThat(GroupBy.parse("   ")).isEqualTo(GroupBy.NONE);
    }

    @Test
    void parsesCaseInsensitivelyAndTrimmed() {
        assertThat(GroupBy.parse("file")).isEqualTo(GroupBy.FILE);
        assertThat(GroupBy.parse("FILE")).isEqualTo(GroupBy.FILE);
        assertThat(GroupBy.parse(" File ")).isEqualTo(GroupBy.FILE);
        assertThat(GroupBy.parse("none")).isEqualTo(GroupBy.NONE);
    }

    @Test
    void anUnknownValueIsRejectedNamingBothLegalValues() {
        // A silent flat page on a typo is a wrong answer the caller cannot detect (R2).
        assertThatThrownBy(() -> GroupBy.parse("files"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("groupBy must be 'none' or 'file' (was: 'files')");
    }

    @Test
    void theWireValueIsTheLowerCaseName() {
        assertThat(GroupBy.NONE.wire()).isEqualTo("none");
        assertThat(GroupBy.FILE.wire()).isEqualTo("file");
    }
}
