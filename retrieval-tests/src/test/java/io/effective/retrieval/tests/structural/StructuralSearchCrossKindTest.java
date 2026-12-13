package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T029/T032a, US1, SC-002) — the design §5 cross-kind OR query over a real indexed
 * Java+properties corpus: exact mixed {@code java.class}+{@code java.method} id-set, deterministic
 * order, {@code EXACT} confidence, and the exact {@code matchedAttributes} disclosure (incl. MULTI
 * any-match). Parameter types resolve to the erased simple name {@code Patient} in this standalone
 * corpus (no classpath), so the parameter glob is {@code *Patient}.
 */
class StructuralSearchCrossKindTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                + "import org.openmrs.Patient;\n"
                + "public class PatientService {\n"
                + "    public Patient savePatient(Patient patient) { return patient; }\n"
                + "    public void deletePatient(Patient patient, String reason) {}\n"
                + "    public int countAll() { return 0; }\n"
                + "}\n");
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/Patient.java",
                "package org.openmrs;\npublic class Patient {}\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    private StructuralSearchOutcome crossKind() {
        return service.structuralSearchOutcome(new StructuralSearchRequest(
                new Or(List.of(
                        new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*Service"))),
                        new And(List.of(new Leaf("kind", "java.method"),
                                new Leaf("containingType", "org.openmrs.api.*"),
                                new Leaf("parameterTypes", "*Patient")))))));
    }

    @Test
    void crossKindOrReturnsExactMixedIdSetInDeterministicOrder() {
        List<String> ids = crossKind().response().data().stream().map(RankedResult::artifactId).toList();
        // qualifiedName order: the class (org.openmrs.api.PatientService) sorts before the methods'
        // qualifiedNames; deletePatient < savePatient. countAll has no Patient param -> excluded.
        assertThat(ids).containsExactly(
                "java.class:org.openmrs.api.PatientService",
                "java.method:org.openmrs.api.PatientService#deletePatient(Patient,String)",
                "java.method:org.openmrs.api.PatientService#savePatient(Patient)");
    }

    @Test
    void everyResultIsExactConfidence() {
        assertThat(crossKind().response().data()).extracting(RankedResult::confidence)
                .containsOnly(Confidence.EXACT);
    }

    @Test
    void rankIsTheDeterministicOrdinalStartingAtOne() {
        List<RankedResult> data = crossKind().response().data();
        assertThat(data).extracting(RankedResult::rank).containsExactly(1, 2, 3);
    }

    @Test
    void matchedAttributesDiscloseExactKeysValuesAndAnyMatchFlag() {
        Map<String, List<MatchedAttribute>> matched = crossKind().matchedAttributes();
        // The class matched on name (SINGLE -> anyMatch=false).
        assertThat(matched.get("java.class:org.openmrs.api.PatientService"))
                .containsExactly(new MatchedAttribute("name", List.of("PatientService"), false));
        // savePatient matched on containingType (SINGLE) + parameterTypes (MULTI -> anyMatch=true).
        assertThat(matched.get("java.method:org.openmrs.api.PatientService#savePatient(Patient)"))
                .containsExactly(
                        new MatchedAttribute("containingType", List.of("org.openmrs.api.PatientService"), false),
                        new MatchedAttribute("parameterTypes", List.of("Patient"), true));
    }
}
