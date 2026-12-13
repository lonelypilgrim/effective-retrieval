package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T056 = **A9**, pipeline half) — MCP and the CLI render the SAME CHARACTERS for one
 * generation's completeness, because there is one renderer.
 *
 * <p>The unit clamps live in the core-api factory's own test. What this cell forbids is different:
 * two SURFACES independently formatting the ratio. That failure is invisible to every per-surface test
 * — {@code "0.046"} and {@code "0.0458"} each look right on their own — and it is easy to reintroduce,
 * because formatting a double at the render site is the obvious thing to write. {@code String.format}
 * makes it worse still: it is locale-sensitive, so two processes on one machine can disagree.
 *
 * <p>Both payloads here come from real runs over the same on-disk generation, through the shipped
 * plugin set, driven by each surface's own public entry point.
 */
class CompletenessMcpCliByteEqualityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static void writeTree(Path projectRoot) throws Exception {
        Path pkg = projectRoot.resolve("src/main/java/com/example");
        Files.createDirectories(pkg);
        Files.writeString(pkg.resolve("Alpha.java"),
                "package com.example;\npublic class Alpha { public void run() {} }\n",
                StandardCharsets.UTF_8);
        Files.writeString(pkg.resolve("Beta.java"),
                "package com.example;\npublic class Beta { public void run() { new Alpha().run(); } }\n",
                StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("notes.txt"), "not claimed by anything\n",
                StandardCharsets.UTF_8);
    }

    private static JsonNode cliIndexPayload(Path projectRoot) throws Exception {
        RetrievalCliFacade facade =
                new RetrievalCliFacade(RetrievalRuntimeFactory.localDefault().create(projectRoot));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        JavaRetrievalCli.execute(
                new String[] {"index", projectRoot.toString(), "--format", "json"}, facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return MAPPER.readTree(out.toString(StandardCharsets.UTF_8).strip());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mcpInspectPayload(Path projectRoot) throws Exception {
        McpToolGateway gateway = McpServerMain.gatewayForTier(true);
        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", projectRoot.toString()));
        for (int attempt = 0; attempt < 100; attempt++) {
            Map<String, Object> payload = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", projectRoot.toString()));
            if ("SUCCEEDED".equals(payload.get("state"))) {
                return payload;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("the async index job never reached SUCCEEDED");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> completenessOf(Map<String, Object> payload) {
        Object group = payload.get("completeness");
        assertThat(group).as("the MCP payload must always carry the completeness group").isNotNull();
        return (Map<String, Object>) group;
    }

    @Test
    void bothSurfacesRenderTheIdenticalCompletenessValueForOneGeneration(@TempDir Path projectRoot)
            throws Exception {
        writeTree(projectRoot);
        JsonNode cli = cliIndexPayload(projectRoot);
        Map<String, Object> mcp = completenessOf(mcpInspectPayload(projectRoot));

        String cliValue = cli.get("completeness").path("value").asText();
        String mcpValue = String.valueOf(mcp.get("value"));

        // Non-vacuity first: two UNKNOWNs are trivially equal, so the equality below would prove
        // nothing if this generation had no ratio. The two .java files of the tree are claimed and
        // contribute; notes.txt is claimed by nothing and is outside the denominator.
        assertThat(cliValue).isNotEqualTo(Completeness.UNKNOWN);
        assertThat(cliValue).isEqualTo(mcpValue);
        assertThat(cli.get("completeness").path("numerator").asInt())
                .isEqualTo(((Number) mcp.get("numerator")).intValue());
        assertThat(cli.get("completeness").path("denominator").asInt())
                .isEqualTo(((Number) mcp.get("denominator")).intValue());
        assertThat(cli.get("completeness").path("basisLabel").asText())
                .isEqualTo(Completeness.BASIS_LABEL)
                .isEqualTo(String.valueOf(mcp.get("basisLabel")));
    }

    @Test
    void neitherSurfaceReDerivesTheRatioFromTheCountsItPublishes(@TempDir Path projectRoot)
            throws Exception {
        writeTree(projectRoot);
        JsonNode cli = cliIndexPayload(projectRoot);

        int numerator = cli.get("completeness").path("numerator").asInt();
        int denominator = cli.get("completeness").path("denominator").asInt();
        String rendered = cli.get("completeness").path("value").asText();

        // The published string must be exactly what the ONE factory produces from the published pair.
        // A surface that formatted its own double lands on "0.67" or "0.666667" here and fails, and a
        // surface that used String.format lands on "0,6667" under a comma-decimal locale.
        assertThat(rendered).isEqualTo(Completeness.of(numerator, denominator, false).value());
        // Four fraction digits, always — never a trimmed "0.4" and never a percentage.
        assertThat(rendered).matches("\\d+\\.\\d{4}");
    }

    @Test
    void theTwoSurfacesAgreeOnTheCensusScalarsToo(@TempDir Path projectRoot) throws Exception {
        writeTree(projectRoot);
        JsonNode cli = cliIndexPayload(projectRoot);
        Map<String, Object> mcp = mcpInspectPayload(projectRoot);

        @SuppressWarnings("unchecked")
        Map<String, Object> mcpCensus = (Map<String, Object>) mcp.get("censusSummary");
        assertThat(mcpCensus).as("the MCP payload must carry the census summary for a bound generation")
                .isNotNull();
        JsonNode cliCensus = cli.get("censusSummary");
        assertThat(cliCensus).isNotNull();
        // The untruncated scalars are what an agent reasons with, so a drift between the surfaces here
        // would be a drift in the answer itself rather than in its formatting.
        assertThat(cliCensus.path("walkedFileCount").asInt())
                .isEqualTo(((Number) mcpCensus.get("walkedFileCount")).intValue());
        assertThat(cliCensus.path("completenessDenominator").asInt())
                .isEqualTo(((Number) mcpCensus.get("completenessDenominator")).intValue());
    }
}
