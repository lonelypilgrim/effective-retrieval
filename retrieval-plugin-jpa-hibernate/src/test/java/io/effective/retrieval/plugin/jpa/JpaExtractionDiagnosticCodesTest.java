package io.effective.retrieval.plugin.jpa;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JpaExtractionDiagnosticCodesTest {
    @Test
    void diagnosticCodesAreStableNamespacedJpaValues() {
        assertThat(java.util.List.of(
                JpaExtractionDiagnosticCodes.PARSE_FAILED,
                JpaExtractionDiagnosticCodes.READ_FAILED,
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED,
                JpaExtractionDiagnosticCodes.RELATIONSHIP_UNRESOLVED,
                JpaExtractionDiagnosticCodes.SCHEMA_QUALIFIED_TABLE_DEFERRED,
                JpaExtractionDiagnosticCodes.EVIDENCE_MISSING,
                JpaExtractionDiagnosticCodes.EVIDENCE_REDUCED_PRECISION,
                JpaExtractionDiagnosticCodes.ENTITY_NAME_UNQUALIFIED,
                JpaExtractionDiagnosticCodes.SUBCLASS_TABLE_UNRESOLVED,
                JpaExtractionDiagnosticCodes.ATTRIBUTE_UNRESOLVED,
                JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE
        )).containsExactly(
                "io.parse_failure",
                "io.read_failure",
                "profile.source_root_missing",
                "profile.source_root_fallback",
                "jpa.annotation_unsupported",
                "jpa.annotation_unverified",
                "jpa.relationship_unresolved",
                "jpa.schema_qualified_table_deferred",
                "jpa.evidence_missing",
                "jpa.evidence_reduced_precision",
                "jpa.entity_name_unqualified",
                "jpa.subclass_table_unresolved",
                "jpa.attribute_unresolved",
                "xml.missing_required_attribute"
        );
    }
}
