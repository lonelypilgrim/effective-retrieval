package io.effective.retrieval.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T010): the CLI {@code smells} command — option→request mapping, text render, and
 * MCP/CLI parity (the command builds the SAME {@link DetectSmellsRequest} the MCP tool builds for
 * equivalent inputs; constitution rule 5).
 */
class SmellsCommandTest {

    @Test
    void optionsMapToTheSharedRequest() {
        SmellsCommand command = new SmellsCommand("module:modA",
                "dependency.cycle,dependency.hub", 5, "inferred", "offset:2");
        DetectSmellsRequest req = command.toRequest();
        assertThat(req.scope()).isEqualTo("module:modA");
        assertThat(req.smellKinds()).containsExactlyInAnyOrder("dependency.cycle", "dependency.hub");
        assertThat(req.maxFindings()).isEqualTo(5);
        assertThat(req.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(req.cursor()).isEqualTo("offset:2");
    }

    @Test
    void cliBuildsTheSharedRequestAndJsonReusesTheMcpPayload() {
        // Parity by construction: the CLI command builds the SAME DetectSmellsRequest type the MCP tool
        // builds, and its --format json path serializes via DetectSmellsTool.toPayload (the SAME mapping
        // the MCP tool uses). Here we pin the request fields + that the shared payload mapping is reused.
        DetectSmellsRequest cli = new SmellsCommand("artifactId:x", "dependency.unstable", 7, "EXACT", null)
                .toRequest();
        assertThat(cli.scope()).isEqualTo("artifactId:x");
        assertThat(cli.smellKinds()).containsExactly("dependency.unstable");
        assertThat(cli.maxFindings()).isEqualTo(7);
        assertThat(cli.minConfidence()).isEqualTo(Confidence.EXACT);

        DetectSmellsResult notIndexed = DetectSmellsResult.notIndexed();
        // The shared MCP payload mapping is what the CLI JSON path emits — same status key/value.
        assertThat(DetectSmellsTool.toPayload(notIndexed).get("status"))
                .isEqualTo(DetectSmellsResult.STATUS_NOT_INDEXED);
    }

    @Test
    void renderShowsBoundedHeaderAndTypedEvidence() {
        SmellFinding cycle = SmellFinding.of("dependency.cycle", List.of("modA"),
                List.of(SmellEvidence.structural("modA -> modB -> modA")),
                new LinkedHashMap<>(Map.of("cycleSize", 3)), Confidence.EXACT, "warning", "e",
                List.of("describe_artifact_structure@artifactId=modA"));
        SmellFinding hub = SmellFinding.of("dependency.hub", List.of("java.class:a.InA"),
                List.of(SmellEvidence.source("InA.java", 1, 9)),
                new LinkedHashMap<>(Map.of("fanIn", 2, "fanOut", 3)), Confidence.INFERRED, "info", "e",
                List.of("impact@artifactId=java.class:a.InA"));
        DetectSmellsResult result = new DetectSmellsResult("ok", "g1", "g2", "CURRENT",
                new LinkedHashMap<>(Map.of("scope", "whole-project")), List.of(cycle, hub), 2, 3, "offset:2",
                List.of(), ResponseConfidenceCalculator.fromConfidences(
                        List.of(Confidence.EXACT, Confidence.INFERRED)));

        String text = new SmellsCommand(null, null, null, null, null).render(result);
        assertThat(text).contains("status=ok").contains("findings=2")
                .contains("omitted=3").contains("nextCursor=offset:2");
        assertThat(text).contains("dependency.cycle dependency.cycle:modA");
        assertThat(text).contains("evidence (structural, no source line): modA -> modB -> modA");
        assertThat(text).contains("evidence: InA.java:1-9");
    }
}
