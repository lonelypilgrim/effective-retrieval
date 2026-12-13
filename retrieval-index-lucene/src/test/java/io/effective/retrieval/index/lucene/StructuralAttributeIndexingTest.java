package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T007, G4) — the generic registry-driven {@code attr.<key>} indexing loop. A fixture
 * artifact yields exactly the attr fields declared for ITS kind (no cross-kind leakage); SINGLE -> one
 * field, MULTI -> one field per element; {@code resolveValue} reads top-level components AND fields; an
 * undeclared fields key is NOT indexed.
 */
class StructuralAttributeIndexingTest {

    private static final StructuralAttribute NAME =
            new StructuralAttribute("java.method", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
    private static final StructuralAttribute CONTAINING_TYPE = new StructuralAttribute(
            "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
    private static final StructuralAttribute PARAMETER_TYPES = new StructuralAttribute(
            "java.method", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
    private static final StructuralAttribute PACKAGE_NAME = new StructuralAttribute(
            "java.class", "packageName", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.method", List.of(NAME, CONTAINING_TYPE, PARAMETER_TYPES),
            "java.class", List.of(PACKAGE_NAME));

    private static Artifact method() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", "org.openmrs.api.PatientService");
        fields.put("parameterTypes", List.of("org.openmrs.Patient", "java.lang.String"));
        fields.put("returnType", "org.openmrs.Patient"); // declared NOWHERE in PROJECTION -> must NOT index
        Evidence evidence = new Evidence("java-source", "Service.java", 10, 12, "savePatient", "m", Confidence.EXACT);
        return new Artifact("java.method:org.openmrs.api.PatientService#savePatient(org.openmrs.Patient)",
                "java.method", "root", "savePatient", "org.openmrs.api.PatientService#savePatient(org.openmrs.Patient)",
                "summary", "text", "Service.java:L10", fields, "java-source", "gen-1", List.of(evidence));
    }

    @Test
    void singleAttributeYieldsOneFieldFromTopLevelComponent() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        // name resolves from the top-level Artifact component (NOT the fields map).
        assertThat(doc.getValues(LuceneIndexSchema.attrField("name"))).containsExactly("savePatient");
    }

    @Test
    void singleAttributeResolvesFromFieldsMap() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("containingType")))
                .containsExactly("org.openmrs.api.PatientService");
    }

    @Test
    void multiAttributeYieldsOneFieldPerElementInOrder() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("parameterTypes")))
                .containsExactly("org.openmrs.Patient", "java.lang.String");
    }

    @Test
    void undeclaredFieldsKeyIsNotIndexed() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("returnType"))).isEmpty();
    }

    @Test
    void noCrossKindLeakage_methodGetsExactlyItsDeclaredAttrFieldNames() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        List<String> attrFieldNames = doc.getFields().stream()
                .map(org.apache.lucene.index.IndexableField::name)
                .filter(LuceneIndexSchema::isAttrField)
                .distinct()
                .sorted()
                .toList();
        // EXACTLY java.method's declared attrs — packageName (a java.class attr) must NOT appear.
        assertThat(attrFieldNames).containsExactly(
                LuceneIndexSchema.attrField("containingType"),
                LuceneIndexSchema.attrField("name"),
                LuceneIndexSchema.attrField("parameterTypes"));
    }

    @Test
    void resolveValueReadsTheTopLevelQualifiedNameComponent() {
        Map<String, List<StructuralAttribute>> projection = Map.of("java.method", List.of(
                new StructuralAttribute("java.method", "qualifiedName",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", projection, d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("qualifiedName")))
                .containsExactly("org.openmrs.api.PatientService#savePatient(org.openmrs.Patient)");
    }

    @Test
    void booleanAndNumberScalarsIndexAsStringTokens() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("flag", Boolean.TRUE);
        fields.put("count", 7);
        Evidence evidence = new Evidence("p", "F.java", 1, 1, "n", "m", Confidence.EXACT);
        Artifact artifact = new Artifact("widget.kind:w", "widget.kind", "root", "w", "w", "s", "t",
                "F.java:L1", fields, "p", "gen-1", List.of(evidence));
        Map<String, List<StructuralAttribute>> projection = Map.of("widget.kind", List.of(
                new StructuralAttribute("widget.kind", "flag", Cardinality.SINGLE, MatchStyle.EXACT, Confidence.EXACT),
                new StructuralAttribute("widget.kind", "count", Cardinality.SINGLE, MatchStyle.EXACT, Confidence.EXACT)));

        Document doc = ArtifactSearchDocument.fromArtifact(artifact, "gen-1", projection, d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("flag"))).containsExactly("true");
        assertThat(doc.getValues(LuceneIndexSchema.attrField("count"))).containsExactly("7");
    }

    @Test
    void emptyProjectionIndexesNoAttrFields() {
        Document doc = ArtifactSearchDocument.fromArtifact(method(), "gen-1", Map.of(), d -> { });
        long attrFields = doc.getFields().stream()
                .map(org.apache.lucene.index.IndexableField::name)
                .filter(LuceneIndexSchema::isAttrField)
                .count();
        assertThat(attrFields).isZero();
    }
}
