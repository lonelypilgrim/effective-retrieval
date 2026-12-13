package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 109 (US2) — end-to-end proof over the REAL {@link ArtifactStructureService} +
 * {@code ServiceLoader} plugin set that registering
 * {@link io.effective.retrieval.plugin.junit.JUnitMethodStructureProvider} suppresses the generic
 * fallback for {@code test.junit.method}, yields {@code responseConfidence == EXACT}, emits the
 * typed identity section, and that the test's OUTGOING {@code tests} edge to its production target
 * is surfaced by the CORE relationships block (not the provider).
 */
class JUnitMethodStructureEndToEndTest {

    private final ArtifactStructureService service =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void testMethodGetsTypedIdentityNoFallbackExactConfidenceAndCoreSurfacedOutgoingTests() {
        String methodId = "test.junit.method:org.openmrs.api.PatientServiceTest#shouldCreatePatient";
        Artifact method = new Artifact(methodId, "test.junit.method", "root", "shouldCreatePatient",
                "org.openmrs.api.PatientServiceTest#shouldCreatePatient", "JUnit test", "shouldCreatePatient",
                "src/test/java/org/openmrs/api/PatientServiceTest.java",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), "tests-junit", "gen-1",
                List.of(new Evidence("tests-junit", "src/test/java/org/openmrs/api/PatientServiceTest.java",
                        42, 42, "shouldCreatePatient", "test method", Confidence.EXACT)));

        Artifact target = new Artifact("java.class:org.openmrs.api.PatientService", "java.class", "root",
                "PatientService", "org.openmrs.api.PatientService", "production class", "PatientService",
                "src/main/java/org/openmrs/api/PatientService.java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/main/java/org/openmrs/api/PatientService.java",
                        10, 10, "PatientService", "class", Confidence.EXACT)));

        Link tests = new Link("tests:" + methodId + "->" + target.id(), methodId, target.id(), "tests",
                Confidence.INFERRED, "test covers production target", Map.of(), "tests-junit", "gen-1",
                List.of(new Evidence("tests-junit", "src/test/java/org/openmrs/api/PatientServiceTest.java",
                        42, 42, "tests", "tests", Confidence.INFERRED)));

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(method, target), List.of(tests));

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(methodId), List.of());

        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("identity");
        StructureSection identity = result.sections().get(0);
        assertThat(identity.items()).extracting(StructureSectionItem::label)
                .containsExactly("method", "qualifiedName", "testClass", "line");
        assertThat(identity.items())
                .extracting(item -> item.label() + "=" + item.value())
                .contains("method=shouldCreatePatient",
                        "qualifiedName=org.openmrs.api.PatientServiceTest#shouldCreatePatient",
                        "testClass=org.openmrs.api.PatientServiceTest");
        assertThat(identity.items().get(3).line()).isEqualTo(42);

        // The OUTGOING tests edge is surfaced by core (the provider does NOT produce it).
        assertThat(result.relationships()).hasSize(1);
        StructureRelationship testsEdge = result.relationships().get(0);
        assertThat(testsEdge.direction()).isEqualTo(Direction.OUTGOING);
        assertThat(testsEdge.type()).isEqualTo("tests");
        assertThat(testsEdge.neighborKind()).isEqualTo("java.class");
        assertThat(testsEdge.neighborName()).isEqualTo("PatientService");
    }

    private static List<String> codes(ArtifactStructure result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }
}
