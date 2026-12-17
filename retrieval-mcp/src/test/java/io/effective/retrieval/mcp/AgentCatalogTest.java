package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentCatalogTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;

    private McpToolGateway catalog(String tier, String names) throws Exception {
        var env = Map.of("ER_MCP_TOOL_TIER", tier, "ER_MCP_TOOLS", names,
                "EFFECTIVE_RETRIEVAL_ROOT", directory.toRealPath().toString());
        return McpServerMain.defaultGateway(env::get, System.err);
    }

    @Test void orderedSubsetIsTheOnlyCallableSet() throws Exception {
        var gateway = catalog("core", " er_project, resolve_symbol ,search_source");
        var names = gateway.descriptors().stream().map(d -> d.name()).toList();
        assertThat(names).containsExactly("er_project", "resolve_symbol", "search_source");
        assertThat(gateway.descriptorFor("impact")).isEmpty();
        assertThat(gateway.descriptorFor("manage_snapshot")).isEmpty();
        assertThrows(IllegalArgumentException.class, () -> gateway.invoke("impact", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> gateway.invokeBounded("impact", Map.of()));
        assertThat(gateway.deliveryDecision()).isNull();
        var result = JSON.valueToTree(gateway.invokeBounded("er_project", Map.of()));
        assertThat(result.path("tools")).isEqualTo(JSON.valueToTree(names));
        assertThat(result.path("freshness").asText()).isEqualTo("MISSING");
        assertThat(result.path("root").asText()).isEqualTo(directory.toRealPath().toString());
    }

    @Test void recoverySelectedCanStillDefer() throws Exception {
        var gateway = catalog("core", "search_artifacts,read_cached_result");
        assertThat(gateway.deliveryDecision()).isNotNull();
        var names = gateway.descriptors().stream().map(d -> d.name()).toList();
        assertThat(names).containsExactly("search_artifacts", "read_cached_result");
        assertThrows(IllegalArgumentException.class, () -> gateway.invoke("er_project", Map.of()));
    }

    @Test void explicitAdvancedSelectionCanIncludeManagement() throws Exception {
        var gateway = catalog(" Advanced ", "manage_project_index,er_project");
        var descriptors = McpServerMain.servedToolDefinitions(gateway);
        assertThat(descriptors).extracting(d -> d.get("name"))
                .containsExactly("manage_project_index", "er_project");
        assertThat(gateway.descriptorFor("manage_snapshot")).isEmpty();
        assertThat(gateway.descriptorFor("trace_boundary_flow")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings={"", "   ", "search_source,", ",er_project", "impact,,er_project",
            "er_project, er_project ", "impact,unknown", "ER_PROJECT", "manage_project_index",
            "er_project,manage_snapshot", "*", "incoming_evidence"})
    void operatorTyposDoNotBroadenAccess(String names) {
        assertThrows(IllegalArgumentException.class, () -> catalog("core", names));
    }

    @Test void invalidTierIsNeverTreatedAsAuthorization() {
        assertThrows(IllegalArgumentException.class, () -> catalog("all", "er_project"));
    }

    @Test void noOverridePreservesTheExperimentalControl() {
        var core = McpServerMain.defaultGateway(key -> null, System.err);
        assertThat(core.descriptors()).hasSize(13);
        assertThat(core.descriptorFor("er_project")).isEmpty();
        assertThat(core.descriptorFor("manage_project_index")).isEmpty();
        var env = Map.of("ER_MCP_TOOL_TIER", "advanced");
        var advanced = McpServerMain.defaultGateway(env::get, System.err);
        assertThat(advanced.descriptors()).hasSize(30);
        assertThat(advanced.descriptorFor("manage_project_index")).isPresent();
        assertThat(advanced.descriptorFor("er_project")).isEmpty();
    }

    private List<JsonNode> exchange(McpToolGateway gateway, String requests) throws Exception {
        var input = new ByteArrayInputStream(requests.getBytes(UTF_8));
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var code = McpServerMain.serve(input, new PrintStream(out), new PrintStream(err), gateway);
        assertThat(code).isZero();
        var results = new java.util.ArrayList<JsonNode>();
        for (String line : out.toString(UTF_8).lines().toList()) {
            var row = JSON.readTree(line);
            assertThat(row.path("jsonrpc").asText()).isEqualTo("2.0");
            results.add(row);
        }
        return results;
    }

    private JsonNode payload(JsonNode reply) throws Exception {
        var content = reply.at("/result/content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.size()).isOne();
        assertThat(content.get(0).path("type").asText()).isEqualTo("text");
        return JSON.readTree(content.get(0).path("text").textValue());
    }

    @Test void stdioSchemaAndInvocationsAgree() throws Exception {
        var gateway = catalog("core", "er_project");
        var result = exchange(gateway, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","id":2,"method":"tools/list"}
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"er_project","arguments":{}}}
                {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"impact","arguments":{}}}
                {"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"er_project","arguments":{"health":false}}}
                """);
        assertThat(result).hasSize(5);
        assertThat(result.get(0).at("/result/protocolVersion").asText()).isEqualTo("2024-11-05");
        var guidance = result.get(0).at("/result/instructions").asText();
        assertThat(guidance).contains("er_project", "tools/list");
        assertThat(guidance).doesNotContain("search_artifacts", "resolve_symbol", "manage_project_index");
        var tools = result.get(1).at("/result/tools");
        assertThat(tools.size()).isOne();
        assertThat(tools.at("/0/name").asText()).isEqualTo("er_project");
        var schema = tools.at("/0/inputSchema");
        assertThat(schema.path("type").asText()).isEqualTo("object");
        assertThat(schema.path("additionalProperties").booleanValue()).isFalse();
        assertThat(schema.at("/properties/health/type").asText()).isEqualTo("boolean");
        assertThat(schema.at("/properties/baseline/type").asText()).isEqualTo("object");
        var project = payload(result.get(2));
        assertThat(project.path("freshness").asText()).isEqualTo("MISSING");
        assertThat(project.path("tools")).isEqualTo(JSON.valueToTree(List.of("er_project")));
        assertThat(result.get(3).has("error")).isTrue();
        assertThat(payload(result.get(4)).path("error").asText()).isEqualTo("invalid_request");
        assertThat(directory.resolve(".effective-retrieval")).doesNotExist();
    }

    @Test void independentServersCannotReuseRootIdentity() throws Exception {
        var first = catalog("core", "er_project");
        var secondRoot = Files.createDirectory(directory.toRealPath().resolve("other"));
        var env = Map.of("ER_MCP_TOOLS", "er_project", "EFFECTIVE_RETRIEVAL_ROOT", secondRoot.toString());
        var second = McpServerMain.defaultGateway(env::get, System.err);
        var a = JSON.valueToTree(first.invoke("er_project", Map.of()));
        var b = JSON.valueToTree(second.invoke("er_project", Map.of()));
        assertThat(a.path("root").asText()).isEqualTo(directory.toRealPath().toString());
        assertThat(b.path("root").asText()).isEqualTo(secondRoot.toString());
        Files.delete(secondRoot);
        var after = JSON.valueToTree(second.invoke("er_project", Map.of()));
        assertThat(after.path("error").asText()).isEqualTo("project_unavailable");
        assertThat(JSON.<JsonNode>valueToTree(first.invoke("er_project", Map.of()))).isEqualTo(a);
    }
    @Test void aReadOnlySubsetCannotRunAnAdministrativeTool() throws Exception {
        var gateway = catalog("advanced", "er_project,search_source");
        var result = exchange(gateway, """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"report"}}}
                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"incoming_evidence","arguments":{}}}
                {"jsonrpc":"2.0","id":3,"method":"tools/list"}
                """);
        assertThat(result).hasSize(3);
        assertThat(result.get(0).has("error")).isTrue();
        assertThat(result.get(1).has("error")).isTrue();
        assertThat(result.get(2).at("/result/tools").size()).isEqualTo(2);
        assertThat(result.get(2).at("/result/tools/1/name").asText()).isEqualTo("search_source");
        assertThat(directory.resolve(".effective-retrieval")).doesNotExist();
    }

    @Test void selectionAndRootAreReadAtStartupOnly() throws Exception {
        var env = new java.util.HashMap<String,String>();
        env.put("ER_MCP_TOOLS","er_project");
        env.put("EFFECTIVE_RETRIEVAL_ROOT",directory.toRealPath().toString());
        var gateway = McpServerMain.defaultGateway(env::get, System.err);
        var listed = McpServerMain.serializedToolsList(gateway);
        env.put("ER_MCP_TOOL_TIER","advanced");
        env.put("ER_MCP_TOOLS","manage_snapshot");
        env.put("EFFECTIVE_RETRIEVAL_ROOT","invalid");
        var page = JSON.valueToTree(gateway.invoke("er_project", Map.of()));
        assertThat(page.path("root").asText()).isEqualTo(directory.toRealPath().toString());
        assertThat(page.path("freshness").asText()).isEqualTo("MISSING");
        assertThat(gateway.descriptorFor("manage_snapshot")).isEmpty();
        assertThat(McpServerMain.serializedToolsList(gateway)).isEqualTo(listed);
    }

    @Test void emptyAndRelativeRootOverridesRejectAtStartup() {
        var env = new java.util.HashMap<String,String>();
        env.put("ER_MCP_TOOLS","er_project");
        for (String override : List.of("","relative",".")) {
            env.put("EFFECTIVE_RETRIEVAL_ROOT",override);
            assertThrows(IllegalArgumentException.class,
                    () -> McpServerMain.defaultGateway(env::get, System.err));
        }
    }

    @Test void aSubsetWithoutProjectCheckDoesNotSuggestIt() throws Exception {
        var gateway = catalog("core", "search_source");
        String message = McpServerMain.initializeResult(gateway, null).get("instructions").toString();
        assertThat(message).contains("tools/list");
        assertThat(message).doesNotContain("er_project", "impact", "search_artifacts", "get_code_fragment");
    }

    @Test void explicitlySelectingTheControlRosterStillUsesSelectionGuidance() throws Exception {
        var control = McpServerMain.defaultGateway(key -> null, System.err);
        var names = control.descriptors().stream().map(d -> d.name()).toList();
        var selected = catalog("core", String.join(",", names));
        var first = McpServerMain.initializeResult(control, null);
        var second = McpServerMain.initializeResult(selected, null);
        assertThat(first.get("instructions").toString()).contains("search_artifacts");
        assertThat(second.get("instructions").toString()).contains("tools/list");
        assertThat(second.get("instructions").toString()).doesNotContain("manage_project_index");
        assertThat(second.get("serverInfo")).isEqualTo(first.get("serverInfo"));
        assertThat(second.get("capabilities")).isEqualTo(first.get("capabilities"));
        assertThat(McpServerMain.serializedToolsList(selected))
                .isEqualTo(McpServerMain.serializedToolsList(control));
    }
}
