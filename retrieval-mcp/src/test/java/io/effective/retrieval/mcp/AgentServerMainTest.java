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

    private boolean strict() {
        return io.effective.retrieval.core.runtime.service.AgentCapabilities.probe(directory).strict();
    }

    @Test void instructionsWithoutDiagnosticsNameNoUnavailableTools() {
        env.put(SELECT,"er_lookup");
        assertThat(launch()).isZero();
        assertThat(out.toString()).contains("tools/list").contains("Check request errors")
                .doesNotContain("er_project",directory.toString());
    }

    @Test void explicitDisabledNamesCannotBeInvoked() throws Exception {
        env.put(SELECT,"er_project,find_usages");
        var selected=gateway();
        assertThat(selected.descriptors()).hasSize(2);
        for(String name:List.of("er_lookup",SEMANTIC,"open_source","find_callers")) {
            assertThat(selected.descriptorFor(name)).isEmpty();
            assertThrows(IllegalArgumentException.class,()->selected.invoke(name,Map.of()));
        }
        var answer=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(selected.invoke("er_project",Map.of()));
        assertThat(answer.at("/capabilities/semantic").asText()).isEqualTo("excluded");
        assertThat(answer.at("/capabilities/references").asText()).isEqualTo("excluded");
        assertThat(answer.at("/capabilities/operations").size()).isEqualTo(2);
        assertThat(answer.at("/capabilities/operations/er_project").asText()).isEqualTo("eligible");
        assertThat(answer.at("/capabilities").toString()).doesNotContain(directory.toString());
    }

    @Test void unsupportedStrictRootKeepsOrdinaryTools() throws Exception {
        Assumptions.assumeTrue(directory.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var initial=Files.getPosixFilePermissions(directory);
        var writable=EnumSet.copyOf(initial);
        writable.add(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE);
        try {
            Files.setPosixFilePermissions(directory,writable);
            assertThat(strict()).isFalse();
            var home=directory.resolve("cache");
            env.put(HOME,home.toString());
            assertThat(launch()).isZero();
            assertThat(out.toString()).contains("open_source","cite_source","verification")
                    .doesNotContain(SEMANTIC,"semantic");
            out.reset();
            var fallback=gateway();
            assertThat(fallback.descriptors().stream().map(d->d.name()))
                    .containsExactly("er_lookup","find_callers","find_usages","open_source","cite_source",
                            "er_project","navigate_java","find_change_tests","trace_service_candidates");
            assertThat(launch()).isZero();
            assertThat(out.toString()).contains("sites","indexed","verification");
            out.reset();
            var caps=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(fallback.invoke("er_project",Map.of()));
            assertThat(caps.at("/capabilities/verification").asText()).isEqualTo("file");
            assertThat(caps.at("/capabilities/references").asText()).isEqualTo("eligible");
            assertThat(caps.at("/capabilities/semantic").asText()).isEqualTo("unsupported");
            assertThat(caps.at("/model").asText()).isEqualTo("qwen_configured");
            assertThat(caps.toString()).doesNotContain(home.toString());
            env.remove(HOME);
            var noHome=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(gateway().invoke("er_project",Map.of()));
            assertThat(noHome.at("/capabilities/semantic").asText()).isEqualTo("unconfigured");
            assertThat(noHome.at("/model").asText()).isEqualTo("unconfigured");
            env.put(HOME,home.toString());
            Files.setPosixFilePermissions(directory,initial);
            var later=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(fallback.invoke("er_project",Map.of()));
            assertThat(later.at("/capabilities/semantic").asText()).isEqualTo("unsupported");
            Files.setPosixFilePermissions(directory,writable);
            assertThrows(IllegalArgumentException.class,()->fallback.invoke(SEMANTIC,Map.of()));
            env.put("ER_BEHAVIOR_THRESHOLD","9999");
            refused();
            env.remove("ER_BEHAVIOR_THRESHOLD");
            env.put(SELECT,"open_source,er_lookup,"+SEMANTIC+",er_project");
            var selected=gateway();
            var json=new com.fasterxml.jackson.databind.ObjectMapper();
            var info=json.valueToTree(selected.invoke("er_project",Map.of()));
            assertThat(info.at("/capabilities/operations/"+SEMANTIC).asText()).isEqualTo("unsupported");
            for (var mode:List.of("file","symbol")) {
                var request=Map.<String,Object>of("query","Order","mode",mode,"references",true);
                var unavailable=json.valueToTree(selected.invoke("er_lookup",request));
                assertThat(unavailable.at("/error").asText()).isEqualTo("references_unavailable");
                assertThat(unavailable.has("rows")).isFalse();
            }
            var open=json.valueToTree(selected.invoke("open_source",Map.of("ref","a".repeat(32))));
            assertThat(open.at("/error").asText()).isEqualTo("references_unavailable");
            for (var name:List.of("er_lookup",SEMANTIC)) {
                var request=new HashMap<String,Object>();
                request.put("query","save");
                if(name.equals("er_lookup")) request.put("mode","semantic");
                var error=json.valueToTree(selected.invoke(name,request));
                assertThat(error.at("/error").asText()).isEqualTo("platform_unavailable");
                assertThat(error.has("rows")).isFalse();
                assertThat(error.has("sourceRef")).isFalse();
                request.put("verification","file");
                assertThat(json.valueToTree(selected.invoke(name,request)).at("/error").asText()).isEqualTo("invalid_request");
                request.remove("verification");
                request.put("query"," ");
                var invalid=json.valueToTree(selected.invoke(name,request));
                assertThat(invalid.at("/error").asText()).isEqualTo("invalid_request");
            }
            assertThat(home).doesNotExist();
            assertThat(directory).isEmptyDirectory();
        } finally {
            Files.setPosixFilePermissions(directory,initial);
        }
    }

    @Test void completeDeterministicSurface() throws Exception {
        Assumptions.assumeTrue(strict());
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
        assertThat(gateway().descriptors()).hasSize(strict()?10:9);
        assertThat(launch()).isZero();
        if(strict()) assertThat(out.toString()).contains(SEMANTIC, "semantic");
        else assertThat(out.toString()).doesNotContain(SEMANTIC,"semantic");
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
