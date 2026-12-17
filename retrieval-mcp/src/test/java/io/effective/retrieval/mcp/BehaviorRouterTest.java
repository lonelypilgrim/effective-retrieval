package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class BehaviorRouterTest {
    @TempDir Path directory;
    Path root,home;
    Map<String,String> env;
    static final String TOOL="search_code_by_behavior";
    static final String SET=TOOL+",open_source,er_lookup";
    ObjectMapper json=new ObjectMapper();
    @BeforeEach void configure() throws Exception {
        root=directory.toRealPath();
        home=root.resolveSibling(root.getFileName()+"-none");
        env=new HashMap<>(Map.of("ER_MCP_TOOLS",SET,"EFFECTIVE_RETRIEVAL_ROOT",root.toString(),
                "ER_BEHAVIOR_HOME",home.toString()));
    }
    McpToolGateway gateway() {return McpServerMain.defaultGateway(env::get,System.err);}
    JsonNode catalog(McpToolGateway gateway) throws Exception {
        var input="""
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
            {"jsonrpc":"2.0","method":"notifications/initialized"}
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            """;
        var out=new ByteArrayOutputStream();
        var err=new ByteArrayOutputStream();
        int exit=McpServerMain.serve(new ByteArrayInputStream(input.getBytes(UTF_8)),
                new PrintStream(out),new PrintStream(err),gateway);
        assertThat(exit).isZero();
        var messages=out.toString(UTF_8).lines().toList();
        assertThat(messages).hasSize(2);
        var response=json.readTree(messages.getLast());
        assertThat(response.path("id").intValue()).isEqualTo(2);
        assertThat(response.has("error")).isFalse();
        return response.at("/result/tools");
    }
    @Test void noAutomaticSelectionOrCacheAccess() throws Exception {
        env.remove("ER_MCP_TOOLS");
        var gateway=gateway();
        assertThat(gateway.descriptorFor(TOOL)).isEmpty();
        assertThat(gateway.descriptorFor("er_lookup")).isEmpty();
        assertThrows(IllegalArgumentException.class,()->gateway.invoke(TOOL,Map.of("query","save")));
        assertThat(catalog(gateway).toString()).doesNotContain(TOOL,"ER_BEHAVIOR");
        assertThat(root).isEmptyDirectory();
        assertThat(home).doesNotExist();
    }
    @Test void requiresAnExplicitStoreAndReader() {
        env.remove("ER_BEHAVIOR_HOME");
        assertThrows(IllegalArgumentException.class,this::gateway);
        env.put("ER_BEHAVIOR_HOME",home.toString());
        for(String invalid:List.of(TOOL,TOOL+",er_lookup",TOOL+",cite_source",SET+","+TOOL)) {
            env.put("ER_MCP_TOOLS",invalid);
            assertThrows(IllegalArgumentException.class,this::gateway);
        }
        env.put("ER_MCP_TOOLS",SET);
        env.put("ER_BEHAVIOR_THRESHOLD","9999");
        assertThrows(IllegalArgumentException.class,this::gateway);
        env.remove("ER_BEHAVIOR_THRESHOLD");
        env.put("ER_BEHAVIOR_PARTIAL","yes");
        assertThrows(IllegalArgumentException.class,this::gateway);
    }
    @Test void configuredCatalogIsStaticEvenWhenOffline() throws Exception {
        var gateway=gateway();
        assertThat(gateway.descriptors().stream().map(d->d.name())).containsExactly(TOOL,"open_source","er_lookup");
        JsonNode tools=catalog(gateway);
        assertThat(tools.size()).isEqualTo(3);
        assertThat(tools.at("/0/name").asText()).isEqualTo(TOOL);
        var schema=tools.at("/0/inputSchema");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.at("/required/0").asText()).isEqualTo("query");
        assertThat(schema.at("/properties/limit/maximum").asInt()).isEqualTo(5);
        assertThat(schema.at("/properties/query/maxLength").asInt()).isEqualTo(1024);
        assertThat(schema.at("/properties/maxBytes/minimum").asInt()).isEqualTo(1024);
        assertThat(schema.at("/properties/maxBytes/maximum").asInt()).isEqualTo(32768);
        assertThat(schema.at("/properties/cutoff/minimum").asInt()).isEqualTo(-1);
        assertThat(schema.at("/properties/cutoff/maximum").asInt()).isEqualTo(1);
        assertThat(schema.at("/properties/semanticCursor").has("pattern")).isTrue();
        assertThat(schema.at("/properties/family").has("pattern")).isTrue();
        assertThat(schema.at("/properties").has("mode")).isFalse();
        assertThat(tools.at("/2/inputSchema/properties/mode/enum").toString()).contains("semantic","description");
        assertThat(tools.at("/2/inputSchema/properties/cutoff")).isEqualTo(schema.at("/properties/cutoff"));
        assertThat(tools.toString()).doesNotContain(home.toString(),"policy/grant","vectors/");
        assertThat(home).doesNotExist();
        assertThat(root).isEmptyDirectory();
    }
    @Test void deterministicCatalogRemainsExactWhenDisabled() throws Exception {
        env.put("ER_MCP_TOOLS","er_lookup");
        var one=gateway();
        assertThat(one.descriptorFor("er_lookup").orElseThrow().inputSchemaRef()).endsWith("/er_lookup.schema.json");
        assertThat(catalog(one).toString()).doesNotContain("semanticCursor","\"semantic\"");
        env.put("ER_MCP_TOOLS","er_lookup,open_source");
        env.remove("ER_BEHAVIOR_HOME");
        var plain=gateway();
        assertThat(catalog(plain).toString()).doesNotContain("semanticCursor","\"semantic\"");
        assertThat(plain.descriptorFor(TOOL)).isEmpty();
        var result=json.valueToTree(plain.invokeBounded("er_lookup",Map.of("mode","semantic","query","save")));
        assertThat(result.path("error").asText()).isEqualTo("invalid_request");
    }
    @Test void sameErrorOnBothRoutesAndIndependentLiteralLookup() throws Exception {
        Files.writeString(root.resolve("Example.java"),"class Example { void work(){} }");
        var gateway=gateway();
        var search=json.valueToTree(gateway.invokeBounded(TOOL,Map.of("query","work")));
        var lookup=json.valueToTree(gateway.invokeBounded("er_lookup",Map.of("mode","semantic","query","work")));
        assertThat(search.path("error").asText()).isNotBlank();
        assertThat(lookup).isEqualTo(search);
        assertThat(lookup.toString()).doesNotContain(home.toString(),root.toString());
        var plain=json.valueToTree(gateway.invokeBounded("er_lookup",Map.of("mode","literal","query","work","sourceScope",".")));
        assertThat(plain.toString()).contains("Example.java");
        assertThat(plain.has("error")).isFalse();
        var file=json.valueToTree(gateway.invokeBounded("er_lookup",Map.of("mode","file","query","Example.java")));
        assertThat(file.toString()).contains("Example.java");
        assertThat(file.has("error")).isFalse();
        assertThat(home).doesNotExist();
    }
    @Test void agentCannotChoosePolicyOrTriggerWork() {
        var gateway=gateway();
        for(String field:List.of("mode","encoder","root","cache","refresh","watch","partial","grant","profile","threshold")) {
            var result=json.valueToTree(gateway.invokeBounded(TOOL,Map.of("query","x",field,true)));
            assertThat(result.path("error").asText()).isEqualTo("invalid_request");
        }
        for(String action:List.of("refresh","purge","init","watch","manage_project_index")) {
            assertThat(gateway.descriptorFor(action)).isEmpty();
            assertThrows(IllegalArgumentException.class,()->gateway.invoke(action,Map.of()));
        }
        var inline=json.valueToTree(gateway.invokeBounded("er_lookup",Map.of("mode","semantic","query","save","inline",true)));
        assertThat(inline.path("error").asText()).isEqualTo("invalid_request");
        var bad=json.valueToTree(gateway.invokeBounded("er_lookup",Map.of("mode","semantic","query","save","minScore",.5)));
        assertThat(bad.path("error").asText()).isEqualTo("invalid_request");
    }
    @Test void selectionRemovesOtherRoute() {
        env.put("ER_MCP_TOOLS","open_source,er_lookup");
        var first=gateway();
        assertThat(first.descriptorFor(TOOL)).isEmpty();
        assertThrows(IllegalArgumentException.class,()->first.invokeBounded(TOOL,Map.of()));
        env.put("ER_MCP_TOOLS","open_source,"+TOOL);
        var second=gateway();
        assertThat(second.descriptorFor("er_lookup")).isEmpty();
        assertThrows(IllegalArgumentException.class,()->second.invokeBounded("er_lookup",Map.of()));
    }
    @Test void projectReportsSelectionWithoutOpeningTheStore() {
        for (var names:List.of("open_source,er_lookup","open_source,"+TOOL,SET)) {
            env.put("ER_MCP_TOOLS","er_project,"+names);
            var selected=gateway();
            env.remove("ER_BEHAVIOR_HOME");
            JsonNode report=json.valueToTree(selected.invokeBounded("er_project",Map.of()));
            assertThat(report.path("model").asText()).isEqualTo("qwen_configured");
            assertThat(report.toString()).doesNotContain(home.toString());
            assertThat(report.path("freshness").asText()).isEqualTo("MISSING");
            assertThat(home).doesNotExist();
            JsonNode invalid=json.valueToTree(selected.invokeBounded("er_project",Map.of("health",false)));
            assertThat(invalid.has("model")).isFalse();
            assertThat(invalid.path("error").asText()).isEqualTo("invalid_request");
            env.put("ER_BEHAVIOR_HOME",home.toString());
        }
        for(var names:List.of("er_project","er_project,er_lookup","er_project,open_source")) {
            env.put("ER_MCP_TOOLS",names);
            JsonNode report=json.valueToTree(gateway().invokeBounded("er_project",Map.of()));
            assertThat(report.path("model").asText()).isEqualTo("unconfigured");
        }
        env.remove("ER_BEHAVIOR_HOME");
        env.put("ER_MCP_TOOLS","er_project,open_source,er_lookup");
        JsonNode report=json.valueToTree(gateway().invokeBounded("er_project",Map.of()));
        assertThat(report.path("model").asText()).isEqualTo("unconfigured");
    }
}
