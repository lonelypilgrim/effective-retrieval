package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class AgentLookupCatalogTest {
    @TempDir Path dir;
    Path root;
    McpToolGateway gateway;
    ObjectMapper mapper = new ObjectMapper();
    McpToolGateway create(String names) {
        var env=Map.of("ER_MCP_TOOLS",names,"EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        return McpServerMain.defaultGateway(env::get,System.err);
    }
    @BeforeEach void setup() throws Exception {
        root=dir.toRealPath();
        gateway=create("er_lookup");
    }
    JsonNode invoke(Map<String,Object> args) {
        return mapper.valueToTree(gateway.invokeBounded("er_lookup",args));
    }
    List<JsonNode> stdio(Map<String,Object> args) throws Exception {
        var requests="""
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
            {"jsonrpc":"2.0","method":"notifications/initialized"}
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"er_lookup","arguments":%s}}
            """.formatted(mapper.writeValueAsString(args));
        var input=new ByteArrayInputStream(requests.getBytes(UTF_8));
        var output=new ByteArrayOutputStream();
        var err=new ByteArrayOutputStream();
        int code=McpServerMain.serve(input,new PrintStream(output),new PrintStream(err),gateway);
        assertThat(code).isZero();
        var replies=new ArrayList<JsonNode>();
        for(String line:output.toString(UTF_8).lines().toList()) replies.add(mapper.readTree(line));
        assertThat(replies).hasSize(3);
        for(int i=0;i<3;i++) {
            assertThat(replies.get(i).path("id").asInt()).isEqualTo(i+1);
            assertThat(replies.get(i).has("error")).isFalse();
        }
        return replies;
    }
    @Test void explicitCatalogDoesNotGrantHiddenTools() {
        assertThat(gateway.descriptors()).hasSize(1);
        assertThat(gateway.descriptors().getFirst().name()).isEqualTo("er_lookup");
        assertThat(gateway.descriptorFor("er_lookup")).isPresent();
        assertThat(gateway.descriptorFor("er_project")).isEmpty();
        assertThat(gateway.descriptorFor("search_source")).isEmpty();
        assertThat(gateway.descriptorFor("resolve_symbol")).isEmpty();
        assertThat(gateway.descriptorFor("search_artifacts")).isEmpty();
        assertThat(gateway.deliveryDecision()).isNull();
        assertThrows(IllegalArgumentException.class,()->gateway.invoke("er_project",Map.of()));
        assertThrows(IllegalArgumentException.class,()->gateway.invokeBounded("search_source",Map.of()));
        assertThrows(IllegalArgumentException.class,()->create("er_lookup,er_lookup"));
        assertThrows(IllegalArgumentException.class,()->create("er_lookup,er_missing"));
        assertThrows(IllegalArgumentException.class,()->create("er_lookup,manage_project_index"));
        var control=McpServerMain.defaultGateway(k->null,System.err);
        assertThat(control.descriptorFor("er_lookup")).isEmpty();
        assertThrows(IllegalArgumentException.class,()->control.invoke("er_lookup",Map.of("query","Model.java")));
    }
    @Test void stdioRealSchemaAndSortedMatches() throws Exception {
        Files.writeString(root.resolve("Foo.java"),"");
        Files.writeString(root.resolve("Bar.java"),"");
        var frames=stdio(Map.of("mode","file","query","*.java"));
        var guide=frames.getFirst().at("/result/instructions").asText();
        assertThat(guide).contains("tools/list");
        assertThat(guide).doesNotContain("er_project","search_source","manage_project_index");
        var tools=frames.get(1).at("/result/tools");
        assertThat(tools.size()).isOne();
        var tool=tools.get(0);
        assertThat(tool.path("name").asText()).isEqualTo("er_lookup");
        assertThat(tool.path("description").asText()).contains("literal","file","symbol","description");
        var input=tool.get("inputSchema");
        assertThat(input.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(input.at("/required/0").asText()).isEqualTo("query");
        assertThat(input.at("/properties/query/maxLength").asInt()).isEqualTo(1024);
        assertThat(input.at("/properties/limit/minimum").asInt()).isOne();
        assertThat(input.at("/properties/limit/maximum").asInt()).isEqualTo(20);
        assertThat(input.at("/properties/maxBytes/minimum").asInt()).isEqualTo(1024);
        assertThat(input.at("/properties/maxBytes/maximum").asInt()).isEqualTo(32768);
        assertThat(input.at("/properties/mode/enum").size()).isEqualTo(5);
        assertThat(input.at("/properties/fileMatch/enum").size()).isEqualTo(5);
        assertThat(input.at("/properties/sourceScope/type").asText()).isEqualTo("string");
        assertThat(input.at("/properties/sourceCursor/type").asText()).isEqualTo("string");
        assertThat(input.at("/properties/expandMatch/type").asText()).isEqualTo("string");
        assertThat(input.at("/properties/fileCursor/type").asText()).isEqualTo("string");
        assertThat(input.at("/properties/minScore/minimum").asInt(-1)).isZero();
        assertThat(input.at("/properties/minScore/maximum").asInt()).isOne();
        var result=mapper.readTree(frames.getLast().at("/result/content/0/text").textValue());
        assertThat(result.path("status").asText()).isEqualTo("matches");
        assertThat(result.path("mode").asText()).isEqualTo("file");
        assertThat(result.at("/rows/0/path").asText()).isEqualTo("Bar.java");
        assertThat(result.at("/rows/1/path").asText()).isEqualTo("Foo.java");
        assertThat(result.path("truncated").asBoolean(true)).isFalse();
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    @Test void noCommonRowFieldsLostOnWire() throws Exception {
        Files.writeString(root.resolve("Repeated.java"),"a\n".repeat(24));
        Map<String,Object> args=Map.of("mode","literal","sourceScope",".","query","a","maxBytes",4096);
        var page=invoke(args);
        var frames=stdio(args);
        var raw=frames.getLast().at("/result/content/0/text").textValue();
        assertThat(raw.getBytes(UTF_8).length).isLessThanOrEqualTo(4096);
        var wire=mapper.readTree(raw);
        assertThat(wire).isEqualTo(page);
        assertThat(wire.has("rowsDefaults")).isFalse();
        assertThat(wire.get("rows").size()).isEqualTo(20);
        assertThat(wire.get("observed").asInt()).isEqualTo(24);
        assertThat(wire.get("remaining").asInt()).isEqualTo(4);
        assertThat(wire.get("truncated").asBoolean()).isTrue();
        var tokens=new HashSet<String>();
        int line=0;
        for(var row:wire.get("rows")) {
            assertThat(row.path("line").asInt()).isEqualTo(++line);
            assertThat(row.path("snippet").asText()).isEqualTo("a");
            assertThat(row.path("path").asText()).isEqualTo("Repeated.java");
            assertThat(tokens.add(row.path("expandMatch").asText())).isTrue();
        }
        assertThat(tokens).doesNotContain("",wire.get("sourceCursor").asText());
        var again=new HashMap<>(args);
        again.put("sourceCursor",wire.get("sourceCursor").asText());
        var next=invoke(again);
        assertThat(next.get("rows").size()).isEqualTo(4);
        assertThat(next.at("/rows/0/line").asInt()).isEqualTo(21);
        assertThat(next.at("/rows/3/line").asInt()).isEqualTo(24);
        assertThat(next.has("sourceCursor")).isFalse();
        assertThat(next.get("remaining").asInt()).isZero();
        assertThat(next.get("truncated").asBoolean()).isFalse();
    }

    @Test void profileMatchesOnlySelectedSources() throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        Files.writeString(root.resolve("Main.java"),"class Main {\n  int variable;\n}");
        Files.writeString(root.resolve(".env"),"variable=credential");
        Files.writeString(Files.createDirectory(root.resolve("target")).resolve("Other.java"),"int variable;");
        var page=invoke(Map.of("query","\"variable\""));
        assertThat(page.path("scope").asText()).isEqualTo("profile text");
        assertThat(page.path("query").asText()).isEqualTo("variable");
        assertThat(page.path("rows").size()).isOne();
        var row=page.at("/rows/0");
        assertThat(row.path("path").asText()).isEqualTo("Main.java");
        assertThat(row.path("line").asInt()).isEqualTo(2);
        assertThat(row.path("column").asInt()).isEqualTo(7);
        assertThat(row.path("snippet").asText()).contains("variable");
        assertThat(row.path("possiblyShortened").asBoolean(true)).isFalse();
        assertThat(row.has("artifactId")).isFalse();
        assertThat(page.toString()).doesNotContain("credential","Other.java");
        assertThat(page.has("generation")).isFalse();
        assertThat(page.has("sourceCursor")).isFalse();
        var clean=invoke(Map.of("query","nomatch","mode","literal"));
        assertThat(clean.path("rows").size()).isZero();
        assertThat(clean.path("next").asText()).contains("absence");
        Files.createSymbolicLink(root.resolve(".hidden"),root);
        var refused=invoke(Map.of("query","\"variable\""));
        assertThat(refused.path("error").asText()).isEqualTo("scope_unavailable");
        assertThat(refused.path("next").asText()).contains("sourceScope");
        assertThat(refused.has("rows")).isFalse();
    }

    @Test void projectAndLookupShareRootPin() throws Exception {
        var path=Files.writeString(root.resolve("Foo.java"),"foo");
        gateway=create("er_project,er_lookup");
        assertThat(gateway.descriptors().stream().map(d -> d.name())).containsExactly("er_project","er_lookup");
        var p=mapper.<JsonNode>valueToTree(gateway.invoke("er_project",Map.of()));
        assertThat(p.get("root").asText()).isEqualTo(root.toString());
        assertThat(p.get("tools").get(1).asText()).isEqualTo("er_lookup");
        assertThat(invoke(Map.of("query","Foo.java")).get("observed").asInt()).isOne();
        assertThat(invoke(Map.of("query","Foo")).get("error").asText()).isEqualTo("index_unavailable");
        Files.delete(path);
        assertThat(invoke(Map.of("query","Foo.java")).get("observed").asInt()).isZero();
        assertThat(invoke(Map.of("query","Foo.java","fileMatch","indexed")).get("error").asText()).isEqualTo("index_unavailable");
        assertThat(invoke(Map.of("query","Foo.java","fileCursor","bogus")).get("error").asText()).isEqualTo("stale_search");
        assertThat(invoke(Map.of("query","Foo.java","mode","symbol","fileMatch","indexed")).get("error").asText()).isEqualTo("invalid_request");
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }
}
