package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T009): the {@code detect_smells} MCP tool — descriptor pins, the 176 unknown-param rejection
 * seam, input→request mapping, and the deterministic payload contract (full required key set; conditional
 * omittedCount/nextCursor; typed evidence shapes).
 */
class DetectSmellsToolTest {

    private static DetectSmellsTool tool() {
        return new DetectSmellsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService()));
    }

    @Test
    void descriptorPinsNameSchemaAndCliParity() {
        PluginToolDescriptor descriptor = tool().descriptor();
        assertThat(descriptor.name()).isEqualTo("detect_smells");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/detect_smells.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/detect_smells.schema.json");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65_536);
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void unknownParameterIsNotInTheAllowedSet() {
        // Feature 266 (US3): the unknown-parameter rejection moved to the CENTRAL seam (McpServerMain.callTool);
        // the tool's KNOWN_KEYS still pins the allowed set (the source of the central map). End-to-end rejection
        // through the gateway is asserted in UnknownParameterSeamTest.
        assertThat(DetectSmellsTool.KNOWN_KEYS).doesNotContain("bogus");
        assertThat(DetectSmellsTool.KNOWN_KEYS).contains("scope", "deliveryPolicy");
    }

    @Test
    void deliveryPolicyIsAKnownKeyNotARejection() {
        Map<String, Object> payload = tool().handle(Map.of("deliveryPolicy", "auto"));
        assertThat(payload.get("error")).isNull();
        assertThat(payload.get("status")).isEqualTo(DetectSmellsResult.STATUS_NOT_INDEXED);
    }

    @Test
    void inputMapsToTheSharedRequest() {
        DetectSmellsRequest req = DetectSmellsTool.toRequest(Map.of(
                "scope", "module:modA",
                "smellKinds", List.of("dependency.cycle", "dependency.hub"),
                "maxFindings", 5,
                "minConfidence", "inferred",
                "cursor", "offset:2"));
        assertThat(req.scope()).isEqualTo("module:modA");
        assertThat(req.smellKinds()).containsExactlyInAnyOrder("dependency.cycle", "dependency.hub");
        assertThat(req.maxFindings()).isEqualTo(5);
        assertThat(req.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(req.cursor()).isEqualTo("offset:2");
    }

    @Test
    void smellKindsAcceptsCommaSeparatedString() {
        DetectSmellsRequest req = DetectSmellsTool.toRequest(Map.of(
                "smellKinds", "dependency.cycle, dependency.unstable"));
        assertThat(req.smellKinds()).containsExactlyInAnyOrder("dependency.cycle", "dependency.unstable");
    }

    @Test
    void unboundFacadeReturnsHonestNotIndexedEnvelope() {
        Map<String, Object> payload = tool().handle(Map.of());
        assertThat(payload.get("status")).isEqualTo(DetectSmellsResult.STATUS_NOT_INDEXED);
        assertThat(payload.get("freshness")).isEqualTo("NOT_INDEXED");
        assertThat(payload.get("findingsCount")).isEqualTo(0);
        assertThat(payload).doesNotContainKey("omittedCount");
        assertThat(payload).doesNotContainKey("nextCursor");
    }

    @Test
    void payloadEmitsTypedEvidenceShapesAndBoundedKeys() {
        SmellFinding cycle = SmellFinding.of("dependency.cycle", List.of("modA"),
                List.of(SmellEvidence.structural("modA -> modB -> modA")),
                new java.util.LinkedHashMap<>(Map.of("cycleSize", 3)), Confidence.EXACT, "warning", "e",
                List.of("describe_artifact_structure@artifactId=modA"));
        SmellFinding hub = SmellFinding.of("dependency.hub", List.of("java.class:a.InA"),
                List.of(SmellEvidence.source("InA.java", 1, 1)),
                new java.util.LinkedHashMap<>(Map.of("fanIn", 2, "fanOut", 3)), Confidence.INFERRED, "info",
                "e", List.of("impact@artifactId=java.class:a.InA"));
        DetectSmellsResult result = new DetectSmellsResult("ok", "g1", "g2", "CURRENT",
                new java.util.LinkedHashMap<>(Map.of("scope", "whole-project")),
                List.of(cycle, hub), 2, 4, "offset:2", List.of(),
                ResponseConfidenceCalculator.fromConfidences(List.of(Confidence.EXACT, Confidence.INFERRED)));

        Map<String, Object> payload = DetectSmellsTool.toPayload(result);
        assertThat(payload.keySet()).contains("status", "generationId", "graphGenerationId", "freshness",
                "scopeEcho", "findings", "findingsCount", "diagnostics", "responseConfidence");
        assertThat(payload.get("omittedCount")).isEqualTo(4);
        assertThat(payload.get("nextCursor")).isEqualTo("offset:2");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) payload.get("findings");
        assertThat(findings).hasSize(2);
        // structural evidence carries detail + NO path/line.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cycleEv = (List<Map<String, Object>>) findings.get(0).get("evidence");
        assertThat(cycleEv.get(0).get("structural")).isEqualTo(true);
        assertThat(cycleEv.get(0).get("detail")).isEqualTo("modA -> modB -> modA");
        assertThat(cycleEv.get(0)).doesNotContainKey("path");
        // source evidence carries path + 1-based lines + structural=false.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hubEv = (List<Map<String, Object>>) findings.get(1).get("evidence");
        assertThat(hubEv.get(0).get("structural")).isEqualTo(false);
        assertThat(hubEv.get(0).get("path")).isEqualTo("InA.java");
        assertThat(hubEv.get(0).get("lineStart")).isEqualTo(1);
        assertThat(findings.get(0).get("severityBand")).isEqualTo("warning");
        assertThat(findings.get(1).get("confidence")).isEqualTo("INFERRED");
    }
}
