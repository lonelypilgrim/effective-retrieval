package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (review C1/T1): exercises the actual compact wire shape of {@code explain_flow} via
 * {@link ExplainFlowTool#toPayload} + {@link ResponseJson#compact} (the prior contract test asserted
 * the raw record shape, which no longer reaches the wire). Verifies the uniform ArtifactRef on each
 * step, the {@code stepGenerationId} rename, the data-store reference shape, and that the confidence
 * bands serialize as strings.
 */
class ExplainFlowCompactPayloadTest {

    @Test
    @SuppressWarnings("unchecked")
    void compactFlowPayloadEmitsUniformStepRefsAndStringConfidence() {
        String id = "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";
        String src = "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java:L128-L145";
        FlowStep step = new FlowStep(1, 1, "java.method:entry", id, "java.method", "savePatient",
                "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "service", "link", "calls",
                Confidence.EXACT, 1.0, "reason", "java-source", "step-gen", src, List.of(), "both");
        FlowExplanationResult flow = new FlowExplanationResult("java.method:entry", "gen-flow",
                GenerationFreshnessState.CURRENT, "1 flow step", List.of(step), null, List.of());
        // attach a data store via the back-compat-free full result
        FlowExplanationResult withStore = new FlowExplanationResult("java.method:entry", "gen-flow",
                GenerationFreshnessState.CURRENT, "1 flow step", List.of(step), null, List.of(), null,
                List.of(new FlowDataStore("db.table:orders", "ORDERS", "db.table", "writes")));

        Map<String, Object> payload =
                (Map<String, Object>) ResponseJson.compact(ExplainFlowTool.toPayload(withStore));

        Map<String, Object> s = ((List<Map<String, Object>>) payload.get("steps")).getFirst();
        // uniform compact ArtifactRef identity — id (not artifactId), structured location, no flat string.
        assertThat(s).containsEntry("id", id).containsEntry("name", "savePatient")
                .containsEntry("kind", "java.method");
        assertThat(s).doesNotContainKeys("artifactId", "sourceLocation");
        assertThat(s.get("location")).isInstanceOf(Map.class);
        assertThat((Map<String, Object>) s.get("location"))
                .containsEntry("path", "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java")
                .containsEntry("startLine", 128).containsEntry("endLine", 145);
        // flow-specific fields, incl. the stepGenerationId rename (avoids the top-level generationId clash).
        assertThat(s).containsEntry("linkType", "calls").containsEntry("order", 1)
                .containsEntry("stepGenerationId", "step-gen").doesNotContainKey("generationId");

        // data store reference: id (from artifactId) + name/kind/accessMode.
        Map<String, Object> ds = ((List<Map<String, Object>>) payload.get("dataStoresReached")).getFirst();
        assertThat(ds).containsEntry("id", "db.table:orders").containsEntry("name", "ORDERS")
                .containsEntry("kind", "db.table").containsEntry("accessMode", "writes");

        // confidence bands are strings, not enum objects (review C2).
        assertThat(((Map<String, Object>) payload.get("responseConfidence")).get("highest")).isEqualTo("EXACT");
    }
}
