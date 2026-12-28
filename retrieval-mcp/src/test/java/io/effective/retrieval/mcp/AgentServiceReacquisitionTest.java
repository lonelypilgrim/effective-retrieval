package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentServicePathsTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class AgentServiceReacquisitionTest {
    private final AgentServicePathsTest t=new AgentServicePathsTest();
    private static final String ID="java.method:p.First#run()";
    private static final String MENU=TOOL+",open_source,cite_source";
    private static final String FILE="impl/src/main/java/p/First.java";
    private static final Map<String,Object> REQUEST=Map.of("id",ID,"references",true);

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.start(MENU);
    }

    private JsonNode use(String name,Map<String,Object> args) {
        return t.mapper.valueToTree(t.gateway.invokeBounded(name,args));
    }

    private JsonNode cite(String ref) {
        return use("cite_source",Map.of("ref",ref,"role","declaration"));
    }

    private void denied(JsonNode result,String code) {
        t.refused(result,code);
        assertThat(result.has("target")).isFalse();
        assertThat(result.has("generation")).isFalse();
        assertThat(result.toString()).doesNotContain("sourceRef","sourceRole","snippet",FILE);
    }

    private String token(JsonNode result,String status,String id,int line) throws Exception {
        t.status(result,status);
        assertThat(t.mapper.writeValueAsBytes(result).length).isLessThanOrEqualTo(6144);
        assertThat(result.at("/target/id").asText()).isEqualTo(id);
        assertThat(result.at("/target/path").asText()).isEqualTo(FILE);
        assertThat(result.at("/target/line").asInt()).isEqualTo(line);
        assertThat(result.at("/target/sourceRole").asText()).isEqualTo("declaration");
        String ref=result.at("/target/sourceRef").asText();
        assertThat(ref).matches("[0-9a-f]{32}");
        assertThat(result.findValues("sourceRef")).hasSize(1);
        return ref;
    }

    @Test void declarationBoundToGenerationEvenWithSeveralCalls() throws Exception {
        t.index();
        var old=t.call(Map.of("id",ID));
        assertThat(old.findValues("sourceRef")).isEmpty();
        var page=t.call(REQUEST);
        String ref=token(page,"candidates",ID,8);
        assertThat(page.get("candidates")).isEqualTo(old.get("candidates"));
        var citation=cite(ref);
        assertThat(citation.path("status").asText()).isEqualTo("citation");
        assertThat(citation.path("role").asText()).isEqualTo("declaration");
        assertThat(citation.path("path").asText()).isEqualTo(FILE);
        assertThat(citation.path("line").asInt()).isEqualTo(8);
        assertThat(citation.path("snippet").asText()).contains("public void run()");
        assertThat(citation.path("generation")).isEqualTo(old.get("generation"));
        assertThat(citation.path("id").asText()).isEqualTo(ID);
        assertThat(citation.path("untrusted").asBoolean()).isTrue();
        var opened=use("open_source",Map.of("ref",ref));
        assertThat(opened.path("status").asText()).isEqualTo("source");
        assertThat(opened.path("line").asInt()).isEqualTo(8);
        denied(use("open_source",Map.of("ref",ref,"line",2)),"invalid_request");
        denied(use("cite_source",Map.of("ref",ref,"role","handler")),"stale_reference");
        var newer=t.call(Map.of("id",ID,"references",true,"verification","strict"));
        assertThat(token(newer,"candidates",ID,8)).isNotEqualTo(ref);
        assertThat(t.call(Map.of("id",ID))).isEqualTo(old);
    }

    @Test void exactUnusedOverloadHasDeclarationOnly() throws Exception {
        t.write("impl","First",IMPL.replace("    @Override","    public void run(int n) {}\n    @Override"));
        t.index();
        String other="java.method:p.First#run(int)";
        var result=t.call(Map.of("id",other,"references",true));
        String ref=token(result,"no_candidates",other,7);
        assertThat(result.path("candidates").size()).isZero();
        assertThat(cite(ref).path("snippet").asText()).contains("run(int n)");
        assertThat(token(t.call(REQUEST),"candidates",ID,9)).isNotEqualTo(ref);
        denied(t.call(Map.of("id","java.method:p.First#run(long)","references",true)),"target_not_found");
    }

    @Test void noAmbientGrantsOrFallback() throws Exception {
        for(Object flag:List.of(false,"true",1,Map.of(),List.of(true)))
            denied(t.call(Map.of("id",ID,"references",flag)),"invalid_request");
        for(String key:List.of("line","path","name","fileRef","sourceRef","verification","inline","cursor")) {
            var args=new HashMap<>(REQUEST);
            args.put(key,"sites");
            denied(t.call(args),"invalid_request");
        }
        denied(t.call(Map.of("name","run","path",FILE,"line",8,"references",true)),"invalid_request");
        denied(t.call(Map.of("route","/flow","verb","GET","references",true)),"invalid_request");
        t.index();
        t.start(TOOL);
        denied(t.call(REQUEST),"references_unavailable");
        assertThat(t.call(Map.of("id",ID)).path("status").asText()).isEqualTo("candidates");
        t.start(TOOL+",cite_source");
        String ref=token(t.call(REQUEST),"candidates",ID,8);
        assertThat(cite(ref).get("id").asText()).isEqualTo(ID);
        t.start(TOOL+",open_source");
        String opened=token(t.call(REQUEST),"candidates",ID,8);
        assertThat(use("open_source",Map.of("ref",opened)).get("id").asText()).isEqualTo(ID);
        t.start(MENU);
        denied(cite(ref),"stale_reference");
        denied(cite(opened),"stale_reference");
    }

    @Test void oldGrantCannotCrossEditOrPredecessor() throws Exception {
        t.index();
        String ref=token(t.call(REQUEST),"candidates",ID,8);
        Files.writeString(t.file("impl","First"),"\n",StandardOpenOption.APPEND);
        denied(cite(ref),"stale_reference");
        denied(t.call(REQUEST),"evidence_unavailable");
        t.index();
        denied(t.call(REQUEST),"full_index_required");
        denied(cite(ref),"stale_reference");
    }

    @Test void sessionResetExpiresOldGrant() throws Exception {
        t.index();
        String ref=token(t.call(REQUEST),"candidates",ID,8);
        McpServerMain.initializeResult(t.gateway,null);
        denied(cite(ref),"stale_reference");
        assertThat(token(t.call(REQUEST),"candidates",ID,8)).isNotEqualTo(ref);
    }

    @Test void schemaLimitsFlagToIdBranch() throws Exception {
        try(var in=getClass().getResourceAsStream("/mcp/agent/"+TOOL+".schema.json")) {
            var schema=t.mapper.readTree(in);
            var input=schema.path("inputSchema");
            assertThat(input.at("/properties/references/const").isBoolean()).isTrue();
            assertThat(input.at("/properties/references/const").booleanValue()).isTrue();
            for(var branch:input.path("oneOf")) {
                assertThat(branch.path("properties").has("references"))
                        .isEqualTo(branch.path("properties").has("id"));
            }
            assertThat(schema.at("/outputSchema/properties/target/properties/sourceRef/type").asText())
                    .isEqualTo("string");
        }
    }
}
