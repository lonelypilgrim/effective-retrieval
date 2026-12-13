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
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 (FR-019, SC-008, Principle V): the CLI {@code tool-docs} command and the MCP {@code get_tool_docs}
 * tool route through ONE shared {@code ToolDocsService}, so their structured results are byte-identical for the
 * same inputs — a known tool, a {@code --section}, an unknown tool, and an unknown section.
 */
class ToolDocsCliParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final GetToolDocsTool MCP = new GetToolDocsTool();

    @Test
    void cliAndMcpAgreeForAKnownToolAllSections() throws Exception {
        assertParity(new String[] {"tool-docs", "traverse"}, Map.of("toolName", "traverse"), 0);
    }

    @Test
    void cliAndMcpAgreeForASpecificSection() throws Exception {
        assertParity(new String[] {"tool-docs", "assemble_fix_context", "--section", "output"},
                Map.of("toolName", "assemble_fix_context", "section", "output"), 0);
    }

    @Test
    void cliAndMcpAgreeForAssembleRelatedContext() throws Exception {
        // Feature 199: the 3 previously-rejected tools serve identical docs over CLI and MCP.
        assertParity(new String[] {"tool-docs", "assemble_related_context"},
                Map.of("toolName", "assemble_related_context"), 0);
    }

    @Test
    void cliAndMcpAgreeForReadCachedResult() throws Exception {
        assertParity(new String[] {"tool-docs", "read_cached_result"},
                Map.of("toolName", "read_cached_result"), 0);
    }

    @Test
    void cliAndMcpAgreeForGetToolDocs() throws Exception {
        // get_tool_docs documents itself with byte-identical results on both surfaces.
        assertParity(new String[] {"tool-docs", "get_tool_docs"},
                Map.of("toolName", "get_tool_docs"), 0);
    }

    @Test
    void cliAndMcpAgreeForAnUnknownToolError() throws Exception {
        assertParity(new String[] {"tool-docs", "does_not_exist"},
                Map.of("toolName", "does_not_exist"), 2);
    }

    @Test
    void cliAndMcpAgreeForAnUnknownSectionError() throws Exception {
        assertParity(new String[] {"tool-docs", "search_artifacts", "--section", "bogus"},
                Map.of("toolName", "search_artifacts", "section", "bogus"), 2);
    }

    private void assertParity(String[] cliArgs, Map<String, Object> mcpInput, int expectedExit) throws Exception {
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

        JsonNode cliJson = JSON.readTree(outBytes.toString(StandardCharsets.UTF_8));
        // The MCP tool's structured result serialized through the SAME ResponseJson choke point the CLI uses.
        Object mcpResult = MCP.handle(mcpInput);
        JsonNode mcpJson = JSON.readTree(ResponseJson.toJson(mcpResult));

        assertThat(cliJson).as("CLI ≡ MCP for %s", java.util.Arrays.toString(cliArgs)).isEqualTo(mcpJson);
    }
}
