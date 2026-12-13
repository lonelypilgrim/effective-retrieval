package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Map;

/** Feature 292 (T044) — CLI resolve limit boundaries mirror MCP parse + payload. */
class ResolveCliLimitBoundaryTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void zeroLimitClampsWithDiagnosticParity() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        String cliJson = runResolve(service, "--name", "A", "--limit", "0");
        String mcpJson = mcpJson(service, Map.of("name", "A", "limit", 0));
        assertThat(cliJson).isEqualTo(mcpJson);
        JsonNode node = JSON.readTree(cliJson);
        assertThat(node.get("diagnostics").toString()).contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }

    @Test
    void overCeilingLimitClampsWithDiagnosticParity() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        String cliJson = runResolve(service, "--name", "A", "--limit", "99");
        String mcpJson = mcpJson(service, Map.of("name", "A", "limit", 99));
        assertThat(cliJson).isEqualTo(mcpJson);
    }

    @Test
    void nonNumericLimitClampsToDefaultWithDiagnosticParity() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        String cliJson = runResolve(service, "--name", "A", "--limit", "abc");
        String mcpJson = mcpJson(service, Map.of("name", "A", "limit", "abc"));
        assertThat(cliJson).isEqualTo(mcpJson);
        JsonNode node = JSON.readTree(cliJson);
        assertThat(node.get("diagnostics").toString()).contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
        assertThat(node.has("unique")).isTrue();
    }

    @Test
    void defaultLimitUsedWhenFlagAbsent() throws Exception {
        var methods = new java.util.ArrayList<io.effective.retrieval.core.api.model.Artifact>();
        for (int i = 0; i < 12; i++) {
            methods.add(ResolveCliTestSupport.javaMethod(
                    "java.method:n" + i + "#m", "m", "n" + i + "#m", "n" + i));
        }
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, methods);
        String cliJson = runResolve(service, "--name", "m");
        String mcpJson = mcpJson(service, Map.of("name", "m"));
        assertThat(cliJson).isEqualTo(mcpJson);
        JsonNode node = JSON.readTree(cliJson);
        assertThat(node.has("candidates")).isTrue();
        assertThat(node.get("candidates").size()).isEqualTo(10);
    }

    @Test
    void noneVariantCliMatchesMcp() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        String cliJson = runResolve(service, "--name", "Zed");
        String mcpJson = mcpJson(service, Map.of("name", "Zed"));
        assertThat(cliJson).isEqualTo(mcpJson);
    }

    @Test
    void missingNameExitsUsageWithRejectPayload() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(
                new String[]{"resolve", "--format", "json"},
                new RetrievalCliFacade(ResolveCliTestSupport.indexedService(projectRoot, List.of())),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).isEqualTo(2);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("invalid_parameters");
    }

    private static String runResolve(RetrievalService service, String... args) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[] full = new String[args.length + 3];
        full[0] = "resolve";
        full[1] = "--format";
        full[2] = "json";
        System.arraycopy(args, 0, full, 3, args.length);
        int code = JavaRetrievalCli.execute(full, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static String mcpJson(RetrievalService service, Map<String, Object> input) {
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(input);
        if (parsed.reject() != null) {
            return ResponseJson.toJson(parsed.reject());
        }
        return ResponseJson.toJson(ResolveSymbolTool.toPayload(
                new McpRetrievalFacade(service).resolveSymbol(parsed.request())));
    }
}
