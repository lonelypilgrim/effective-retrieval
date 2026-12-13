package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US2 (T024): every composite tool that emits a full artifact REFERENCE produces it from
 * the one {@link io.effective.retrieval.core.api.output.ArtifactRefFactory}, so the references share
 * the uniform compact {@code ArtifactRef} shape: {@code id}/{@code name}/{@code kind}/{@code location}
 * (a structured object with {@code rangePrecision}+{@code coordinateSource}) and NEVER the dropped
 * {@code artifactId} / flat {@code sourceLocation} string. The location VALUES may differ by precision
 * source (string-derived for impact/flow, primary-evidence for fix-context subject), but the SHAPE is
 * identical. Built from the same underlying {@code java.method} for an apples-to-apples comparison.
 */
class UniformArtifactRefShapeTest {

    private static final String ID = "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";
    private static final String NAME = "savePatient";
    private static final String SRC = "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java:L128-L145";

    @SuppressWarnings("unchecked")
    private static void assertUniformRef(Map<String, Object> ref) {
        assertThat(ref).containsEntry("id", ID).containsEntry("name", NAME).containsEntry("kind", "java.method");
        // dropped redundant fields never appear on any tool's reference.
        assertThat(ref).doesNotContainKeys("artifactId", "sourceLocation");
        // the location is the uniform structured object.
        assertThat(ref.get("location")).isInstanceOf(Map.class);
        Map<String, Object> loc = (Map<String, Object>) ref.get("location");
        assertThat(loc).containsKeys("path", "rangePrecision", "coordinateSource");
        assertThat(loc).containsEntry("path", "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java");
    }

    @Test
    @SuppressWarnings("unchecked")
    void impactHopFlowStepAndFixContextSubjectShareTheUniformRefShape() {
        // impact hop
        ImpactResult impact = new ImpactResult("java.method:caller",
                List.of(new ImpactHop(ID, "java.method", NAME, 1, "calls", SRC, Confidence.EXACT)),
                GenerationFreshnessState.CURRENT, null, List.of());
        Map<String, Object> impactRef =
                ((List<Map<String, Object>>) ImpactTool.toPayload(impact).get("impacted")).getFirst();
        assertUniformRef(impactRef);

        // flow step
        FlowStep step = new FlowStep(1, 1, "java.method:entry", ID, "java.method", NAME,
                "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "service", "link", "calls",
                Confidence.EXACT, 1.0, "reason", "java-source", "gen", SRC, List.of(), "both");
        FlowExplanationResult flow = new FlowExplanationResult("java.method:entry", "gen",
                GenerationFreshnessState.CURRENT, "1 step", List.of(step), null, List.of());
        Map<String, Object> flowRef =
                ((List<Map<String, Object>>) ExplainFlowTool.toPayload(flow).get("steps")).getFirst();
        assertUniformRef(flowRef);

        // fix-context subject
        Subject subject = new Subject(ID, NAME,
                "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "java.method",
                "java.class:org.openmrs.api.impl.PatientServiceImpl",
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java", 128, 145, "EXACT");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null);
        Map<String, Object> subjectRef = (Map<String, Object>) AssembleFixContextTool.toPayload(packet).get("subject");
        assertUniformRef(subjectRef);
    }
}
