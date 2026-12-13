package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US4, FR-006/RC-005, Principle V): the new {@code catalog}/{@code workflows}/{@code routing}
 * sections behave byte-identically on the REAL CLI {@code tool-docs} entrypoint and the REAL MCP
 * {@code GetToolDocsTool.handle} path. Both sides are exercised at the SURFACE — the CLI through
 * {@code JavaRetrievalCli.execute} (real arg parsing + emission), the MCP through {@code handle(...)} — so a
 * CLI-specific regression (arg routing, section passthrough, missing-toolName handling) cannot pass while the
 * service-only tests stay green. Covers the happy paths, the {@code routing} unhappy paths, and the
 * stale-{@code toolName} ignore-and-return equivalence.
 */
class ToolDocsRoutingParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final GetToolDocsTool MCP = new GetToolDocsTool();

    @Test
    void catalogIsByteIdenticalAcrossCliAndMcp() throws Exception {
        assertParity(new String[] {"tool-docs", "--section", "catalog"}, input(null, "catalog"), 0);
    }

    @Test
    void workflowsIsByteIdenticalAcrossCliAndMcp() throws Exception {
        assertParity(new String[] {"tool-docs", "--section", "workflows"}, input(null, "workflows"), 0);
    }

    @Test
    void routingForAKnownToolIsByteIdenticalAcrossCliAndMcp() throws Exception {
        assertParity(new String[] {"tool-docs", "get_artifact", "--section", "routing"},
                input("get_artifact", "routing"), 0);
    }

    @Test
    void catalogIgnoresAStaleToolNameOnBothSurfaces() throws Exception {
        // FR-006: a stale positional toolName is ignored; CLI and MCP both return the no-toolName catalog.
        assertParity(new String[] {"tool-docs", "get_artifact", "--section", "catalog"},
                input("get_artifact", "catalog"), 0);
        // And the served bytes equal the no-toolName catalog.
        assertThat(cliStdout(new String[] {"tool-docs", "get_artifact", "--section", "catalog"}, 0))
                .as("stale-toolName catalog ≡ no-toolName catalog")
                .isEqualTo(cliStdout(new String[] {"tool-docs", "--section", "catalog"}, 0));
    }

    @Test
    void workflowsIgnoresAStaleToolNameOnBothSurfaces() throws Exception {
        assertThat(cliStdout(new String[] {"tool-docs", "made_up", "--section", "workflows"}, 0))
                .as("stale-toolName workflows ≡ no-toolName workflows")
                .isEqualTo(cliStdout(new String[] {"tool-docs", "--section", "workflows"}, 0));
    }

    @Test
    void routingWithoutToolNameIsInvalidParametersOnBothSurfaces() throws Exception {
        assertParity(new String[] {"tool-docs", "--section", "routing"}, input(null, "routing"), 2);
    }

    @Test
    void routingWithUnknownToolNameIsInvalidParametersOnBothSurfaces() throws Exception {
        assertParity(new String[] {"tool-docs", "nope", "--section", "routing"},
                input("nope", "routing"), 2);
    }

    private static Map<String, Object> input(String toolName, String section) {
        Map<String, Object> in = new LinkedHashMap<>();
        if (toolName != null) {
            in.put("toolName", toolName);
        }
        in.put("section", section);
        return in;
    }

    private void assertParity(String[] cliArgs, Map<String, Object> mcpInput, int expectedExit) throws Exception {
        JsonNode cliJson = JSON.readTree(cliStdout(cliArgs, expectedExit));
        Object mcpResult = MCP.handle(mcpInput);
        JsonNode mcpJson = JSON.readTree(ResponseJson.toJson(mcpResult));
        assertThat(cliJson).as("CLI ≡ MCP for %s", java.util.Arrays.toString(cliArgs)).isEqualTo(mcpJson);
    }

    private String cliStdout(String[] cliArgs, int expectedExit) throws Exception {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exit;
        try (PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
             PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            RetrievalCliFacade facade =
                    RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
            exit = JavaRetrievalCli.execute(cliArgs, facade, out, err);
        }
        assertThat(exit).as("CLI exit for %s", java.util.Arrays.toString(cliArgs)).isEqualTo(expectedExit);
        return outBytes.toString(StandardCharsets.UTF_8);
    }
}
