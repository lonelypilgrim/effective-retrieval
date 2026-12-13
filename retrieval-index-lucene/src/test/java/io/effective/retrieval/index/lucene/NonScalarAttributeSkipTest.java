package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T008) — a declared attribute whose value is a Map/nested structure is skipped for that
 * artifact with a {@code non_scalar_attribute} diagnostic; the rest of the document still indexes (no
 * abort). The MULTI element-level check also skips a non-scalar element.
 */
class NonScalarAttributeSkipTest {

    private static final StructuralAttribute PARAMETERS = new StructuralAttribute(
            "java.method", "parameters", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
    private static final StructuralAttribute CONTAINING_TYPE = new StructuralAttribute(
            "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

    private static Artifact methodWithMapParameters() {
        Map<String, Object> fields = new LinkedHashMap<>();
        // The rich parameters value is a List<Map> — non-scalar; the loop must skip + diagnose it.
        fields.put("parameters", List.of(Map.of("name", "p", "type", "org.openmrs.Patient")));
        fields.put("containingType", "org.openmrs.api.PatientService");
        Evidence evidence = new Evidence("java-source", "Service.java", 10, 12, "savePatient", "m", Confidence.EXACT);
        return new Artifact("java.method:Svc#m()", "java.method", "root", "m", "Svc#m()",
                "summary", "text", "Service.java:L10", fields, "java-source", "gen-1", List.of(evidence));
    }

    @Test
    void nonScalarValueIsSkippedWithDiagnostic() {
        List<Diagnostic> collected = new ArrayList<>();
        Map<String, List<StructuralAttribute>> projection =
                Map.of("java.method", List.of(PARAMETERS, CONTAINING_TYPE));

        Document doc = ArtifactSearchDocument.fromArtifact(methodWithMapParameters(), "gen-1", projection,
                collected::add);

        // The non-scalar 'parameters' attr is skipped entirely.
        assertThat(doc.getValues(LuceneIndexSchema.attrField("parameters"))).isEmpty();
        // The rest of the document still indexes (no abort).
        assertThat(doc.getValues(LuceneIndexSchema.attrField("containingType")))
                .containsExactly("org.openmrs.api.PatientService");
        assertThat(doc.get(LuceneIndexSchema.ID)).isEqualTo("java.method:Svc#m()");

        // Exactly one diagnostic with the stable code + artifact id + kind + attribute.
        assertThat(collected).hasSize(1);
        Diagnostic diagnostic = collected.getFirst();
        assertThat(diagnostic.code()).isEqualTo(StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly("java.method:Svc#m()");
        assertThat(diagnostic.details()).containsEntry("kind", "java.method");
        assertThat(diagnostic.details()).containsEntry("attribute", "parameters");
    }

    @Test
    void noSinkStillSkipsNonScalarWithoutThrowing() {
        Map<String, List<StructuralAttribute>> projection = Map.of("java.method", List.of(PARAMETERS));
        Document doc = ArtifactSearchDocument.fromArtifact(methodWithMapParameters(), "gen-1", projection, null);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("parameters"))).isEmpty();
    }
}
