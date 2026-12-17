package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class AgentServerMainTest {
    @TempDir Path directory;
    final Map<String,String> env = new HashMap<>();
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();
    static final String ROOT = "EFFECTIVE_RETRIEVAL_ROOT";
    static final String SELECT = "ER_MCP_TOOLS";
    static final String HOME = "ER_BEHAVIOR_HOME";
    static final String SEMANTIC = "search_code_by_behavior";

    @BeforeEach void prepare() throws IOException {
        directory = directory.toRealPath();
        env.put(ROOT, directory.toString());
    }

    McpToolGateway gateway() throws IOException {
        return AgentServerMain.gateway(env::get, new PrintStream(err));
    }

    int launch(String... args) {
        String request = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
            {"jsonrpc":"2.0","method":"notifications/initialized"}
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            """;
        return AgentServerMain.run(args, env::get, new ByteArrayInputStream(request.getBytes()),
                out, new PrintStream(err));
    }

    void refused() {
        out.reset();
        err.reset();
        assertThat(launch()).isNotZero();
        assertThat(out.size()).isZero();
        assertThat(err.toString()).isNotBlank().doesNotContain(directory.toString());
    }

    @Test void completeDeterministicSurface() throws Exception {
        var gateway = gateway();
        assertThat(gateway.descriptors().stream().map(d -> d.name())).containsExactly(
                "er_lookup", "find_callers", "find_usages", "open_source", "cite_source", "er_project", "navigate_java", "find_change_tests", "trace_service_candidates");
        assertThrows(IllegalArgumentException.class, () -> gateway.invoke(SEMANTIC, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> gateway.invoke("manage_snapshot", Map.of()));
        assertThat(launch()).isZero();
        assertThat(out.toString()).contains("er_project").doesNotContain("semantic", SEMANTIC);
    }

    @Test void optionalHomeOnlyChangesImplicitDefaults() throws Exception {
        env.put(HOME, directory.resolve("unused").toString());
        assertThat(gateway().descriptors()).hasSize(10);
        assertThat(launch()).isZero();
        assertThat(out.toString()).contains(SEMANTIC, "semantic");
        out.reset();
        env.put(SELECT, "er_lookup");
        assertThat(launch()).isZero();
        assertThat(out.toString()).doesNotContain("semantic", SEMANTIC);
        assertThat(gateway().descriptors()).hasSize(1);
        assertThat(directory.resolve("unused")).doesNotExist();
        env.put(SELECT, SEMANTIC);
        refused();
    }

    @Test void tierNeverWidensImplicitDefaults() throws Exception {
        env.put("ER_MCP_TOOL_TIER","advanced");
        assertThat(gateway().descriptors()).hasSize(9);
        env.put(SELECT,"manage_snapshot");
        var only = gateway();
        assertThat(only.descriptors()).hasSize(1);
        assertThat(only.descriptorFor("manage_snapshot")).isPresent();
        assertThrows(IllegalArgumentException.class, () -> only.invoke("er_lookup", Map.of()));
    }

    @Test void invalidSelectionNeverFallsBack() {
        for (String value : List.of("", " ", "er_lookup,", "er_lookup,er_lookup", "oops",
                "manage_snapshot", SEMANTIC + ",open_source")) {
            env.put(SELECT,value);
            refused();
        }
        env.remove(SELECT);
        env.put("ER_MCP_TOOL_TIER","oops");
        refused();
        env.remove("ER_MCP_TOOL_TIER");
        env.put("ER_MCP_TIER","advanced");
        refused();
    }

    @Test void rejectInvalidPathsEvenForRestrictedLaunch() throws Exception {
        env.put(SELECT,"resolve_symbol");
        for (String path : List.of(" ", "relative", directory + "/./bad")) {
            env.put(HOME,path);
            refused();
        }
        env.remove(HOME);
        Path file = Files.createFile(directory.resolve("plain"));
        for (String path : List.of(".", file.toString(), directory + "/missing", directory + "/.")) {
            env.put(ROOT,path);
            refused();
        }
        env.remove(ROOT);
        refused();
    }

    @Test void noCommandLineOverrides() {
        assertThat(launch("serve")).isNotZero();
        assertThat(out.size()).isZero();
    }
}
