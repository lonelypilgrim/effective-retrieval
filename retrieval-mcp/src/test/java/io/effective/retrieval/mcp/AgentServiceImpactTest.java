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
class AgentServiceImpactTest {
    private final AgentServicePathsTest t=new AgentServicePathsTest();
    private static final String TARGET="java.method:p.First#run()";
    private static final String API="java.method:p.Port#run()";
    private static final String IMPL_FILE="impl/src/main/java/p/First.java";
    private static final Map<String,Object> ID=Map.of("id",TARGET);
    private static final Map<String,Object> SITE=Map.of("name","run","path",IMPL_FILE,"line",8);

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
    }

    private JsonNode result(Map<String,Object> request,String status) throws Exception {
        var page=t.call(request);
        t.status(page,status);
        assertThat(page.toString()).isEqualTo(t.call(request).toString());
        assertThat(t.mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(6144);
        assertThat(page.get("sql").textValue()).isEqualTo("unknown");
        assertThat(page.get("backingStore").textValue()).isEqualTo("unknown");
        assertThat(page.get("generation").textValue()).isNotBlank();
        assertThat(page.get("next").textValue()).containsIgnoringCase("static");
        return page;
    }

    @Test void selectorShapeBeforeFileAccess() throws Exception {
        t.start(TOOL);
        for(var extra:List.of("route","verb","compact","evidencePaths","investigation","name","line","path")) {
            var conflict=new HashMap<>(ID);
            conflict.put(extra,"private");
            t.refused(t.call(conflict),"invalid_request");
        }
        for(Object line:List.of(0,-1,2.5,"8",true)) {
            var bad=new HashMap<>(SITE);
            bad.put("line",line);
            t.refused(t.call(bad),"invalid_request");
        }
        for(String path:List.of("../x.java","/tmp/x.java","C:/src/x.java","x//y","a\\b","")) {
            var bad=new HashMap<>(SITE);
            bad.put("path",path);
            t.refused(t.call(bad),"invalid_request");
        }
        for(String id:List.of("run","java.method:x#run","java.class:p.First","java.method:p..First#run()",
                "java.method:p.First#run(,)","java.method:p.First#run()\n","java.method:"+"X".repeat(1024)+"#run()")) {
            t.refused(t.call(Map.of("id",id)),"invalid_request");
        }
        for(String field:SITE.keySet()) {
            var missing=new HashMap<>(SITE);
            missing.remove(field);
            t.refused(t.call(missing),"invalid_request");
        }
        for(var selector:List.of(SITE,ID)) {
            var args=new HashMap<>(selector);
            args.put("verification","sites");
            t.refused(t.call(args),"invalid_request");
            t.refused(t.call(selector),"evidence_unavailable");
        }
    }

    @Test void schemaNamesAllThreeWaysIn() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/"+TOOL+".schema.json")) {
            var schema=t.mapper.readTree(stream);
            var input=schema.path("inputSchema");
            assertThat(input.path("oneOf").size()).isEqualTo(3);
            assertThat(input.has("required")).isFalse();
            assertThat(input.at("/properties/line/minimum").asInt()).isOne();
            assertThat(input.at("/properties/id/type").asText()).isEqualTo("string");
            assertThat(input.path("additionalProperties").asBoolean(true)).isFalse();
            for(String key:List.of("unsupported","unresolved","unexamined","omitted")) {
                assertThat(schema.at("/outputSchema/properties/"+key+"/type").asText()).isEqualTo("integer");
            }
        }
    }

    private String indexedConfidence(JsonNode row) throws Exception {
        var file=t.root.resolve(".effective-retrieval/graph-snapshot.json");
        var matches=new ArrayList<String>();
        try(var in=new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            for(var link:t.mapper.readTree(in).path("links")) {
                if(!link.path("id").equals(row.at("/call/proof"))) continue;
                assertThat(link.path("type").asText()).isEqualTo("calls");
                assertThat(link.path("sourceId")).isEqualTo(row.at("/call/caller"));
                assertThat(link.path("targetId")).isEqualTo(row.at("/call/callee"));
                matches.add(link.path("confidence").asText());
            }
        }
        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst()).isIn("EXACT","INFERRED");
        return matches.getFirst();
    }

    @Test void confirmedBridgeKeepsRepeatedInvocationTokens() throws Exception {
        t.index();
        var page=result(ID,"candidates");
        assertThat(result(SITE,"candidates")).isEqualTo(page);
        assertThat(page.at("/target/id").textValue()).isEqualTo(TARGET);
        assertThat(page.at("/target/path").textValue()).isEqualTo(IMPL_FILE);
        assertThat(page.at("/target/line").asInt()).isEqualTo(8);
        assertThat(page.get("candidates").size()).isEqualTo(2);
        assertThat(page.path("omitted").asInt(-1)).isZero();
        assertThat(page.path("unresolved").asInt(-1)).isZero();
        assertThat(page.path("unexamined").asInt(-1)).isZero();
        int line=9;
        for(var row:page.get("candidates")) {
            assertThat(row.path("verb").asText()).isEqualTo("GET");
            assertThat(row.path("route").asText()).isEqualTo("/flow");
            assertThat(row.path("endpoint").asText()).isEqualTo("spring.endpoint:p.Web#serve()");
            assertThat(row.at("/handler/id").asText()).isEqualTo("java.method:p.Web#serve()");
            assertThat(row.at("/handler/line").asInt()).isEqualTo(8);
            assertThat(row.at("/call/line").asInt()).isEqualTo(line++);
            assertThat(row.at("/call/column").asInt()).isEqualTo(14);
            assertThat(row.at("/call/callee").textValue()).isEqualTo(API);
            assertThat(row.at("/call/confidence").textValue()).isEqualTo(indexedConfidence(row));
            assertThat(row.at("/call/proof").textValue()).contains(":calls:"+API);
            assertThat(row.at("/service/id").textValue()).isEqualTo(API);
            assertThat(row.at("/implementation/id").textValue()).isEqualTo(TARGET);
            assertThat(row.at("/override/proof").textValue()).isEqualTo(TARGET+":overrides:"+API);
            assertThat(row.at("/override/confidence").textValue()).isEqualTo("EXACT");
            assertThat(row.at("/paths/0/answer/table").textValue()).isEqualTo("logs");
            assertThat(row.at("/paths/0/answer/operation").textValue()).isEqualTo("fetch");
            assertThat(row.at("/paths/0/operation/line").asInt()).isEqualTo(9);
            assertThat(row.at("/paths/0/repository/line").asInt()).isEqualTo(3);
        }
        var strict=new HashMap<>(SITE);
        strict.put("verification","strict");
        var checked=result(strict,"candidates");
        assertThat(checked.get("candidates")).isEqualTo(page.get("candidates"));
        assertThat(checked.get("verification").textValue()).isEqualTo("strict");
        assertThat(checked.get("indexedComplete").booleanValue()).isFalse();
        assertThat(t.call(BASIC).has("target")).isFalse();
    }

    @Test void unrelatedMethodAndOverloadedNamesNeverBorrowAHandler() throws Exception {
        t.write("impl","First",IMPL.replace("private Store","public void run(int n) {}\n    private Store"));
        t.write("impl","Other","public class Other { public void run() {} }");
        t.index();
        for(String id:List.of("java.method:p.First#run(int)","java.method:p.Other#run()")) {
            var page=result(Map.of("id",id),"no_candidates");
            assertThat(page.at("/target/id").textValue()).isEqualTo(id);
            assertThat(page.get("candidates").size()).isZero();
            assertThat(page.toString()).doesNotContain("Web.java","/flow");
        }
        t.refused(t.call(Map.of("id",API)),"target_not_found");
        t.refused(t.call(Map.of("id","java.method:p.Gone#run()")),"target_not_found");
        t.refused(t.call(Map.of("name","run","path",IMPL_FILE,"line",100)),"target_not_found");
        assertThat(result(ID,"candidates").at("/target/line").asInt()).isEqualTo(9);
    }

    @Test void sameLineRequiresIdentity() throws Exception {
        t.write("impl","Two","public class Two { public void work() {} public void work(int n) {} }");
        t.index();
        t.refused(t.call(Map.of("name","work","path","impl/src/main/java/p/Two.java","line",2)),"ambiguous_target");
        var exact=result(Map.of("id","java.method:p.Two#work()"),"no_candidates");
        assertThat(exact.at("/target/line").asInt()).isEqualTo(2);
    }

    @Test void concreteDispatchWithTwoHandlersAndAnOrdinaryCaller() throws Exception {
        t.write("web","Web",ConcretePathsTest.SINGLE);
        t.write("impl","Direct",ConcretePathsTest.DIRECT);
        t.write("web","Other",ConcretePathsTest.SINGLE.replace("class Web","class Other")
                .replace("/flow","/second").replace("GetMapping","PostMapping"));
        t.write("web","Helper","public class Helper { Direct service; public void use(){ service.run(); } }");
        t.index();
        var page=result(Map.of("id","java.method:p.Direct#run()"),"candidates");
        assertThat(page.path("unsupported").intValue()).isOne();
        assertThat(page.path("limits").toString()).contains("non_handler");
        assertThat(page.toString()).doesNotContain("Helper");
        var pairs=new ArrayList<String>();
        for(var row:page.path("candidates")) {
            pairs.add(row.path("verb").textValue()+row.path("route").textValue());
            assertThat(row.at("/call/confidence").textValue()).isEqualTo(indexedConfidence(row));
            assertThat(row.has("override")).isFalse();
            assertThat(row.at("/direct/line").asInt()).isEqualTo(3);
            assertThat(row.get("service")).isEqualTo(row.get("implementation"));
            assertThat(row.at("/implementation/line").intValue()).isEqualTo(6);
            assertThat(row.at("/paths/0/answer/operation").textValue()).isEqualTo("fetch");
        }
        assertThat(pairs).containsExactlyInAnyOrder("GET/flow","POST/second");
    }

    @Test void competingAnchorRetainsUnresolvedLeadsWithoutConfirmation() throws Exception {
        t.write("web","Other",WEB.replace("class Web","class Other"));
        t.index();
        var page=result(ID,"no_candidates");
        assertThat(page.get("candidates").size()).isZero();
        assertThat(page.path("limits").toString()).contains("multiple_anchors","unresolved_forward");
        assertThat(page.path("unresolved").asInt()).isEqualTo(2);
        assertThat(page.toString()).doesNotContain("Web.java","Other.java");
    }

    @Test void mappingNotRequiredForHttpEvidence() throws Exception {
        t.write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        t.index();
        var page=result(ID,"candidates");
        assertThat(page.path("candidates").size()).isEqualTo(2);
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.path("limits").toString()).contains("missing_persistence_witness");
        assertThat(page.toString()).doesNotContain("\"answer\"");
    }

    @Test void forwardBudgetCountsPendingLeadsBeforeByteClipping() throws Exception {
        t.write("web","Web",MethodChainsTest.SINGLE);
        for(int i=0;i<9;i++) t.write("web","Extra"+i,
                MethodChainsTest.SINGLE.replace("class Web","class Extra"+i).replace("/flow","/more"+i));
        t.index();
        var page=result(ID,"candidates");
        assertThat(page.path("unexamined").asInt()).isEqualTo(2);
        assertThat(page.path("unresolved").asInt(-1)).isZero();
        assertThat(page.path("limits").toString()).contains("bytes","forward_limit");
        assertThat(page.path("omitted").intValue()).isEqualTo(8-page.path("candidates").size());
        assertThat(page.path("omitted").intValue()).isBetween(1,7);
        for(var row:page.get("candidates")) {
            assertThat(row.at("/implementation/id").asText()).isEqualTo(TARGET);
            assertThat(row.at("/paths/0/answer/route")).isEqualTo(row.path("route"));
        }
    }

    @Test void noTargetDataAfterSourceOrPublicationChange() throws Exception {
        t.index();
        result(SITE,"candidates");
        Files.writeString(t.file("data","Item"),"\n",StandardOpenOption.APPEND);
        t.refused(t.call(ID),"evidence_unavailable");
        t.index();
        t.refused(t.call(SITE),"full_index_required");
    }

    @Test void alteredCallsRefusedEvenBeforeFirstImpactRead() throws Exception {
        t.index();
        t.changeGraph("calls",row->row.put("id","different"));
        t.refused(t.call(ID),"evidence_unavailable");
    }

    @Test void noTestScopeEvenWithExactDeclaration() throws Exception {
        var source=t.root.resolve("impl/src/test/java/p/TestOnly.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source,"package p;\npublic class TestOnly { public void run() {} }\n");
        t.index();
        t.refused(t.call(Map.of("id","java.method:p.TestOnly#run()")),"target_not_found");
        t.refused(t.call(Map.of("name","run","path","impl/src/test/java/p/TestOnly.java","line",2)),"target_not_found");
        assertThat(result(ID,"candidates").get("candidates").size()).isEqualTo(2);
    }

    @Test void unsupportedVerbDoesNotDefaultToGet() throws Exception {
        t.write("web","Web",WEB.replace("GetMapping","RequestMapping"));
        t.index();
        var page=result(SITE,"no_candidates");
        assertThat(page.path("unsupported").asInt()).isOne();
        assertThat(page.path("limits").toString()).contains("unsupported_mapping");
        assertThat(page.path("unresolved").asInt(-1)).isZero();
        assertThat(page.toString()).doesNotContain("Web.java","/flow");
    }

    @Test void neverRecoverFromBridgeDriftByName() throws Exception {
        t.index();
        var before=result(ID,"candidates");
        assertThat(before.path("candidates").size()).isEqualTo(2);
        t.changeGraph("overrides",row->row.put("id","changed"));
        var after=t.call(SITE);
        t.refused(after,"evidence_unavailable");
        assertThat(after.has("target")).isFalse();
        assertThat(after.toString()).doesNotContain("changed",TARGET,API);
    }
}
