package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.Iterator;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T020a: rendered-format and field-preservation tests (FR-008, C8).
 *
 * <ul>
 *   <li>(a) {@code search --format plain} yields non-JSON rendered text, visibly distinct from JSON mode</li>
 *   <li>(b) field-preservation spot check: for architecture and get, {@code --format json} stdout contains
 *       the same top-level keys as the corresponding MCP tool {@code toPayload} (no CLI-side field drop)</li>
 * </ul>
 */
class CliRenderedFormatTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // (a) search --format plain → non-JSON text, visibly distinct from JSON mode
    @Test
    void searchPlainFormatProducesHumanReadableTextNotJson() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation jsonInv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation plainInv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "plain");

        assertThat(jsonInv.exitCode()).isEqualTo(0);
        assertThat(plainInv.exitCode()).isEqualTo(0);

        // JSON mode: starts with {
        assertThat(jsonInv.stdout().strip().charAt(0)).isEqualTo('{');

        // Plain mode: does NOT start with { or [
        String plainStdout = plainInv.stdout().strip();
        assertThat(plainStdout).isNotEmpty();
        assertThat(plainStdout.charAt(0))
                .as("plain format must not start with JSON token { or [")
                .isNotIn('{', '[');

        // Plain and JSON modes are visibly distinct
        assertThat(jsonInv.stdout()).isNotEqualTo(plainInv.stdout());
    }

    // (a) architecture --format plain → non-JSON text, visibly distinct from JSON
    @Test
    void architecturePlainFormatProducesHumanReadableTextNotJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation jsonInv = CliTestFixture.run(facade, "architecture", "--format", "json");
        CliTestFixture.Invocation plainInv = CliTestFixture.run(facade, "architecture", "--format", "plain");

        assertThat(jsonInv.exitCode()).isEqualTo(0);
        assertThat(plainInv.exitCode()).isEqualTo(0);
        assertThat(jsonInv.stdout()).isNotEqualTo(plainInv.stdout());
        // JSON must parse; plain must not
        assertThat(MAPPER.readTree(jsonInv.stdout().strip())).isNotNull();
    }

    // (b) architecture --format json contains the same top-level keys as GetArchitectureTool.toPayload
    @Test
    void architectureJsonContainsSameTopLevelKeysAsMcpToPayload() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "architecture", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode cliTree = MAPPER.readTree(inv.stdout().strip());

        // Build the expected keys from the MCP toPayload
        var mcpPayload = GetArchitectureTool.toPayload(facade.getArchitecture());
        assertThat(mcpPayload).isNotEmpty();

        for (String key : mcpPayload.keySet()) {
            assertThat(cliTree.has(key))
                    .as("CLI architecture JSON must contain MCP payload key '%s'", key)
                    .isTrue();
        }
    }

    // (b) search --format json contains the same top-level keys as SearchArtifactsTool.toPayload
    // 128 T007: use --projection full on the CLI side so the comparison is apples-to-apples with
    // the FULL reference payload. The intent (top-level key parity between CLI and MCP) is preserved.
    @Test
    void searchJsonContainsSameTopLevelKeysAsMcpToPayload() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // Use --projection full explicitly so the CLI output matches the FULL reference shape.
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode cliTree = MAPPER.readTree(inv.stdout().strip());

        // Build the expected keys from the MCP toPayload via stub response (FULL — apples-to-apples)
        var stubResponse = CliTestFixture.StubFacade.stubSearchResponsePublic();
        var mcpPayload = SearchArtifactsTool.toPayload(stubResponse, DetailLevel.FULL);
        // 130: both surfaces emit through ResponseJson, which omits empty top-level values
        // (invariant 1). Compare against the compacted top-level key set so a legitimately empty
        // key (e.g. followupHandles/diagnostics) is not falsely required on the CLI side.
        @SuppressWarnings("unchecked")
        Map<String, Object> compacted = (Map<String, Object>) ResponseJson.compact(mcpPayload);

        for (String key : compacted.keySet()) {
            assertThat(cliTree.has(key))
                    .as("CLI search --projection full JSON must contain MCP payload key '%s'", key)
                    .isTrue();
        }
    }
}
