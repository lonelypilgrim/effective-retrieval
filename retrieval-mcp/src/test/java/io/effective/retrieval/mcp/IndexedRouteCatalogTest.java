package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class IndexedRouteCatalogTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final String pay="java.method:p.Pay#start()";
    final String unused="java.method:p.Api#unused()";
    final String test="java.method:p.PayTest#check()";

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
    }
    Map<String,Object> query(String start,String a,String b) {
        return Map.of("indexedRoute",true,"start",start,"goals",List.of(a,b));
    }
    JsonNode checked(String start,String a,String b,String status) {
        var args=query(start,a,b);
        var result=t.call(CALL,args);
        t.status(result,status);
        assertThat(result.toString()).isEqualTo(t.call(CALL,args).toString());
        assertThat(result).isEqualTo(t.call(CALL,query(start,b,a)));
        assertThat(result.path("coverage").asText()).isEqualTo("indexed");
        assertThat(result.path("sourceComplete").asBoolean(true)).isFalse();
        assertThat(result.path("relation").asText()).isEqualTo("calls");
        assertThat(result.path("limit").asInt()).isEqualTo(3);
        assertThat(result.path("generation").asText()).isNotBlank();
        assertThat(result.path("start").asText()).isEqualTo(start);
        assertThat(result.path("observations").isArray()).isTrue();
        assertThat(result.path("truncated").asBoolean(true)).isFalse();
        assertThat(result.path("limits").size()).isZero();
        assertThat(result.toString()).doesNotContain("sourceRef","fileRef","snippet","private");
        return result;
    }

    @Test void twoCallsSameLinkAreDistinctPaths() throws Exception {
        t.index();
        var tied=checked(pay,TARGET,unused,"tied");
        assertThat(tied.path("distance").intValue()).isOne();
        assertThat(tied.has("winner")).isFalse();
        assertThat(tied.has("path")).isFalse();
        var observations=tied.get("observations");
        assertThat(observations.size()).isEqualTo(2);
        int i=0;
        for(var site:observations) {
            assertThat(site.get("ordinal").intValue()).isEqualTo(i);
            assertThat(site.get("proof").textValue()).contains("calls");
            assertThat(site.get("proof")).isEqualTo(observations.get(0).get("proof"));
            assertThat(site.get("caller").textValue()).isEqualTo(pay);
            assertThat(site.get("callee").textValue()).isEqualTo(TARGET);
            assertThat(site.get("path").textValue()).isEqualTo(SRC);
            assertThat(site.get("line").intValue()).isEqualTo(5+i++);
            assertThat(site.get("column").intValue()).isEqualTo(13);
            assertThat(site.get("confidence").textValue()).isIn("EXACT","INFERRED");
        }
        var ordinary=t.request("id",TARGET);
        t.status(ordinary,"verified");
        assertThat(ordinary.has("observations")).isFalse();
    }

    @Test void uniqueSiteAndReverseOnly() throws Exception {
        t.index();
        var answer=checked(test,TARGET,unused,"unique");
        assertThat(answer.get("distance").intValue()).isOne();
        assertThat(answer.path("winner").asText()).isEqualTo(TARGET);
        assertThat(answer.get("path").toString()).isEqualTo("[0]");
        assertThat(answer.get("observations").size()).isOne();
        assertThat(answer.at("/observations/0/path").asText()).isEqualTo(TEST);
        assertThat(answer.at("/observations/0/line").intValue()).isEqualTo(4);
        var reverse=checked(TARGET,pay,test,"absent");
        assertThat(reverse.get("observations").size()).isZero();
        assertThat(reverse.has("path")).isFalse();
        assertThat(reverse.has("distance")).isFalse();
        assertThat(reverse.has("winner")).isFalse();
        assertThat(reverse.path("sourceComplete").booleanValue()).isFalse();
    }

    @Test void distinctSelectorsOnly() {
        for(String key:List.of("name","id","verification","inline","scope","limit","rows","render","generation","complete")) {
            var args=new HashMap<>(query(pay,TARGET,unused));
            args.put(key,"private notes");
            t.error(t.call(CALL,args),"invalid_request");
        }
        for(String bad:List.of("x","java.method:p.Api","java.method:p.Api#pay(,)","java.method:p.Api#pay()\n")) {
            t.error(t.call(CALL,query(bad,TARGET,unused)),"invalid_request");
            t.error(t.call(CALL,query(pay,bad,unused)),"invalid_request");
        }
        for(var goals:List.of(List.of(),List.of(TARGET),List.of(TARGET,unused,pay),List.of(TARGET,TARGET),
                List.of(pay,TARGET),List.of(TARGET,pay),List.of(TARGET,42))) {
            var args=new HashMap<>(query(pay,TARGET,unused));
            args.put("goals",goals);
            t.error(t.call(CALL,args),"invalid_request");
        }
        var request=new HashMap<>(query(pay,TARGET,unused));
        request.put("indexedRoute","true");
        t.error(t.call(CALL,request),"invalid_request");
        request.put("indexedRoute",false);
        t.error(t.call(CALL,request),"invalid_request");
        request.remove("indexedRoute");
        t.error(t.call(CALL,request),"invalid_request");
        t.error(t.call(CALL,query(pay,TARGET,unused)),"evidence_unavailable");
    }

    @Test void missingCompetitorNeverPermitsWinner() throws Exception {
        t.index();
        var missing="java.method:p.Missing#start()";
        t.error(t.call(CALL,query(test,TARGET,missing)),"target_not_found");
        t.error(t.call(CALL,query(missing,TARGET,unused)),"target_not_found");
        t.error(t.call(CALL,query(test,missing,TARGET)),"target_not_found");
    }

    @Test void staleThenIncremental() throws Exception {
        t.index();
        var req=query(test,TARGET,unused);
        checked(test,TARGET,unused,"unique");
        Files.writeString(t.root.resolve(SRC),"\n",StandardOpenOption.APPEND);
        t.error(t.call(CALL,req),"evidence_unavailable");
        t.index();
        t.error(t.call(CALL,req),"full_index_required");
    }

    @Test void corruptPublication() throws Exception {
        t.index();
        Files.writeString(t.root.resolve(".effective-retrieval/graph-snapshot.json"),"defect");
        t.error(t.call(CALL,query(pay,TARGET,unused)),"evidence_unavailable");
    }

    @Test void publicationGenerationMismatch() throws Exception {
        t.index();
        var manifest=t.root.resolve(".effective-retrieval/index-manifest.json");
        var data=t.mapper.readTree(Files.readString(manifest));
        ((com.fasterxml.jackson.databind.node.ObjectNode)data).put("generationId","another");
        Files.writeString(manifest,data.toString());
        t.error(t.call(CALL,query(pay,TARGET,unused)),"evidence_unavailable");
    }

    @Test void optionalSchemaAndExplicitCoverage() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(stream);
            assertThat(schema.at("/inputSchema/oneOf").size()).isEqualTo(4);
            assertThat(schema.at("/inputSchema/properties/goals/maxItems").asInt()).isEqualTo(2);
            assertThat(schema.at("/inputSchema/properties/goals/minItems").asInt()).isEqualTo(2);
            assertThat(schema.at("/inputSchema/properties/goals/uniqueItems").asBoolean()).isTrue();
            assertThat(schema.at("/outputSchema/properties/observations/type").asText()).isEqualTo("array");
            assertThat(schema.at("/outputSchema/properties/status/enum").toString())
                    .contains("verified","unique","absent","tied","incomplete");
        }
    }
    @Test void unchangedInvocationShapeKeepsUnknownOptionsDenied() throws Exception {
        t.index();
        for(String key:List.of("start","goals","indexedRoute")) {
            var args=new HashMap<String,Object>();
            args.put("name","pay");
            args.put(key,query(pay,TARGET,unused).get(key));
            t.error(t.call(CALL,args),"invalid_request");
        }
        t.status(t.request("id",TARGET),"verified");
        t.status(t.request("id",TARGET,"verification","indexed"),"indexed");
        t.status(t.request("id",TARGET,"verification","sites"),"checked_sites");
    }

    @Test void indexAccessReaderFailure() throws Exception {
        t.index();
        var req=query(pay,TARGET,unused);
        var before=t.call(CALL,req);
        assertThat(before.path("observations").size()).isEqualTo(2);
        var file=t.root.resolve(SRC);
        var target=t.root.resolve("moved");
        Files.move(file,target);
        Files.createSymbolicLink(file,target);
        var answer=t.call(CALL,req);
        t.error(answer,"evidence_unavailable");
        assertThat(answer.has("observations")).isFalse();
        assertThat(answer.has("distance")).isFalse();
        assertThat(answer.has("winner")).isFalse();
        assertThat(answer.toString()).doesNotContain("moved",SRC,pay,TARGET);
    }

    @Test void sameLevelCompetitorCannotBeDroppedAfterFirstGoal() throws Exception {
        Files.writeString(t.root.resolve(TEST),Files.readString(t.root.resolve(TEST)).replace(
                "Api.pay();","Api.pay();\n        Api.unused();"));
        t.index();
        var answer=checked(test,TARGET,unused,"tied");
        assertThat(answer.path("distance").intValue()).isOne();
        var ids=new HashSet<String>();
        for(var row:answer.path("observations")) ids.add(row.get("callee").asText());
        assertThat(ids).containsExactlyInAnyOrder(TARGET,unused);
        assertThat(answer.has("winner")).isFalse();
        assertThat(answer.has("path")).isFalse();
    }
}
