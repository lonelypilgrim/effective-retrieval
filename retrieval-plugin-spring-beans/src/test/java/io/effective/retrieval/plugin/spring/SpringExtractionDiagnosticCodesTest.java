package io.effective.retrieval.plugin.spring;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpringExtractionDiagnosticCodesTest {
    @Test
    void diagnosticCodesAreStableNamespacedContracts() {
        assertThat(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_NAME).isEqualTo("spring.duplicate_bean_name");
        assertThat(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_ALIAS).isEqualTo("spring.duplicate_bean_alias");
        assertThat(SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED).isEqualTo("spring.configured_as_unresolved");
        assertThat(SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS).isEqualTo("spring.injection_ambiguous");
        assertThat(SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED).isEqualTo("spring.injection_unresolved");
        assertThat(SpringExtractionDiagnosticCodes.QUALIFIER_UNRESOLVED).isEqualTo("spring.qualifier_unresolved");
        assertThat(SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED).isEqualTo("spring.annotation_unrecognized");
        assertThat(SpringExtractionDiagnosticCodes.META_ANNOTATION_UNSUPPORTED).isEqualTo("spring.meta_annotation_unsupported");
        assertThat(SpringExtractionDiagnosticCodes.BEAN_METHOD_UNSUPPORTED).isEqualTo("spring.bean_method_unsupported");
        assertThat(SpringExtractionDiagnosticCodes.PARSE_FAILURE).isEqualTo("io.parse_failure");
        assertThat(SpringExtractionDiagnosticCodes.READ_FAILURE).isEqualTo("io.read_failure");
        assertThat(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK).isEqualTo("profile.source_root_fallback");
        assertThat(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING).isEqualTo("profile.source_root_missing");
        assertThat(SpringExtractionDiagnosticCodes.EVIDENCE_REDUCED_PRECISION).isEqualTo("spring.evidence_reduced_precision");
        assertThat(SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE)
                .isEqualTo("xml.missing_required_attribute");
        assertThat(SpringExtractionDiagnosticCodes.MAPPING_PATH_UNRESOLVED).isEqualTo("spring.mapping_path_unresolved");
    }
}
