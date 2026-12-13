package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T002 (FR-015/FR-031, SC-005) — the feature-160 INPUT CONTRACT: feeding the LITERAL 160 constant
 * strings {@code "javadoc"} + {@code "active"} (parsed into the markdown enums) → {@code AUTHORITATIVE}.
 * This test references ONLY markdown enum types + literal strings — NO dependency on
 * retrieval-plugin-javadoc.
 */
class DocTrustVocabularyContractTest {

    // The literal forward-vocabulary strings feature 160 writes (DocTrustFields.DOC_*_VALUE). Hard-coded
    // here so this test cannot compile-depend on the javadoc plugin.
    private static final String FEATURE_160_KIND = "javadoc";
    private static final String FEATURE_160_STATUS = "active";
    private static final String FEATURE_160_TRUST = "AUTHORITATIVE";

    @Test
    void the160ForwardVocabularyDerivesAuthoritative() {
        DocKind kind = DocKind.fromString(FEATURE_160_KIND);
        DocStatus status = DocStatus.fromString(FEATURE_160_STATUS);
        assertThat(kind).isEqualTo(DocKind.JAVADOC);
        assertThat(status).isEqualTo(DocStatus.ACTIVE);
        assertThat(DocTrust.derive(kind, status)).isEqualTo(DocTrust.AUTHORITATIVE);
        assertThat(DocTrust.derive(kind, status).name()).isEqualTo(FEATURE_160_TRUST);
    }

    @Test
    void the160StringValuesAreThePluginEnumValues() {
        assertThat(DocKind.JAVADOC.value()).isEqualTo(FEATURE_160_KIND);
        assertThat(DocStatus.ACTIVE.value()).isEqualTo(FEATURE_160_STATUS);
        assertThat(DocTrust.AUTHORITATIVE.name()).isEqualTo(FEATURE_160_TRUST);
    }

    @Test
    void caseVariantsOfThe160VocabularyStillDeriveAuthoritative() {
        // The tolerant parse accepts case/whitespace variants of the forward vocabulary.
        assertThat(DocTrust.derive(DocKind.fromString("JAVADOC"), DocStatus.fromString("ACTIVE")))
                .isEqualTo(DocTrust.AUTHORITATIVE);
        assertThat(DocTrust.derive(DocKind.fromString(" javadoc "), DocStatus.fromString(" active ")))
                .isEqualTo(DocTrust.AUTHORITATIVE);
    }

    @Test
    void aJavadocKindWithANonActiveStatusDoesNotDeriveAuthoritative() {
        // Only javadoc+active is AUTHORITATIVE; a superseded javadoc (hypothetical) → SUPERSEDED.
        assertThat(DocTrust.derive(DocKind.JAVADOC, DocStatus.SUPERSEDED))
                .isEqualTo(DocTrust.SUPERSEDED);
        assertThat(DocTrust.derive(DocKind.JAVADOC, DocStatus.DRAFT))
                .isEqualTo(DocTrust.INFORMATIONAL); // floor (no specific javadoc+draft rule)
    }
}
