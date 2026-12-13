package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

class ManualLinkSpecTest {

    @Test
    void canonicalCtorStoresTheFourStrings() {
        ManualLinkSpec spec = new ManualLinkSpec(
                "global_property:connection.pool.timeout", "spring.bean:dataSource",
                "configures", "Pool timeout is read by dataSource on startup");

        assertThat(spec.from()).isEqualTo("global_property:connection.pool.timeout");
        assertThat(spec.to()).isEqualTo("spring.bean:dataSource");
        assertThat(spec.type()).isEqualTo("configures");
        assertThat(spec.rationale()).isEqualTo("Pool timeout is read by dataSource on startup");
    }

    @Test
    void trimsAllFourFields() {
        ManualLinkSpec spec = new ManualLinkSpec("  from  ", "\tto\n", "  configures  ", "  why  ");

        assertThat(spec.from()).isEqualTo("from");
        assertThat(spec.to()).isEqualTo("to");
        assertThat(spec.type()).isEqualTo("configures");
        assertThat(spec.rationale()).isEqualTo("why");
    }

    @Test
    void nullFieldsBecomeEmptyStringsWithoutNpe() {
        ManualLinkSpec spec = new ManualLinkSpec(null, null, null, null);

        assertThat(spec.from()).isEmpty();
        assertThat(spec.to()).isEmpty();
        assertThat(spec.type()).isEmpty();
        assertThat(spec.rationale()).isEmpty();
    }

    @Test
    void permissiveRecordDoesNotThrowOnBlankOrInvalidValues() {
        // Blank from/to, blank rationale, and a syntactically-invalid type are all the EMITTER's
        // concern (named diagnostics), so the record itself must never throw.
        assertThatCode(() -> new ManualLinkSpec("   ", "   ", "Has-Risk", "   "))
                .doesNotThrowAnyException();
        ManualLinkSpec blank = new ManualLinkSpec("   ", "   ", "Has-Risk", "   ");
        assertThat(blank.from()).isEmpty();
        assertThat(blank.to()).isEmpty();
        assertThat(blank.type()).isEqualTo("Has-Risk");
        assertThat(blank.rationale()).isEmpty();
    }
}
