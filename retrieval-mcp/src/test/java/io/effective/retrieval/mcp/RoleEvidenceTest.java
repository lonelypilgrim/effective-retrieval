package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class RoleEvidenceTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    static final String A="src/main/java/a/PayController.java";
    static final String B="src/main/java/b/PayController.java";
    static final String CALL_LINE="        Api.pay();";
    String generation;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        for(String file:List.of(A,B)) {
            var path=t.root.resolve(file);
            Files.createDirectories(path.getParent());
            Files.writeString(path,"""
                    package %s;
                    import p.Api;
                    class PayController {
                        void start() {
                    %s
                    %s
                        }
                    }
                    """.formatted(path.getParent().getFileName(),CALL_LINE,CALL_LINE));
        }
    }

    void index() throws Exception {
        t.index();
        var ordinary=t.request("id",TARGET,"verification","sites");
        t.status(ordinary,"checked_sites");
        generation=ordinary.get("generation").textValue();
        assertThat(ordinary.has("roleCount")).isFalse();
        assertThat(ordinary.has("evidenceRole")).isFalse();
        assertThat(ordinary.has("excludedCount")).isFalse();
    }

    Map<String,Object> request(String role) {
        return new HashMap<>(Map.of("name","pay","id",TARGET,"generation",generation,
                "verification","sites","evidenceRole",role));
    }

    Map<String,Object> key(String path,int line,int column) {
        return Map.of("path",path,"line",line,"column",column);
    }

    JsonNode check(Map<String,Object> args,int count,int excluded,int omitted) {
        var page=t.call(CALL,args);
        int returned=count-excluded-omitted;
        t.status(page,returned==0?"no_sites":"checked_sites");
        assertThat(page.get("evidenceRole").textValue()).isEqualTo(args.get("evidenceRole"));
        assertThat(page.get("generation").textValue()).isEqualTo(generation);
        assertThat(page.get("verification").textValue()).isEqualTo("sites");
        assertThat(page.get("coverage").textValue()).isEqualTo("open");
        assertThat(page.get("execution").textValue()).isEqualTo("unknown");
        assertThat(page.get("dispatch").textValue()).isEqualTo("unknown");
        assertThat(page.get("untrusted").booleanValue()).isTrue();
        assertThat(page.get("roleCount").intValue()).isEqualTo(count);
        assertThat(page.get("excludedCount").intValue()).isEqualTo(excluded);
        assertThat(page.get("omittedCount").intValue()).isEqualTo(omitted);
        assertThat(page.get("unresolvedCount").intValue()).isZero();
        assertThat(page.get("truncated").booleanValue()).isEqualTo(omitted>0);
        assertThat(page.get("sites").size()).isEqualTo(returned);
        assertThat(page.at("/target/id").textValue()).isEqualTo(TARGET);
        assertThat(page.at("/target/path").textValue()).isEqualTo(API);
        assertThat(page.at("/target/line").intValue()).isEqualTo(4);
        assertThat(page.toString()).doesNotContain("sourceRef","fileRef","cursor","verifiedCount");
        assertThat(page.path("indexedComplete").asBoolean()).isFalse();
        return page;
    }

    @Test void mixedScopesAndPackageIdentity() throws Exception {
        index();
        var ordinary=t.request("id",TARGET,"verification","sites");
        assertThat(ordinary.get("checkedCount").intValue()).as(ordinary.toString()).isEqualTo(7);
        var both=check(request("both"),5,0,0);
        var controllers=check(request("controller"),4,0,0);
        var tests=check(request("test"),1,0,0);
        for(int i=0;i<4;i++) {
            var row=both.get("sites").get(i);
            assertThat(row).isEqualTo(controllers.get("sites").get(i));
            assertThat(row).isEqualTo(ordinary.get("sites").get(i));
            assertThat(row.get("caller").textValue()).isEqualTo("java.method:"+(i<2?"a":"b")+".PayController#start()");
            assertThat(row.get("path").textValue()).isEqualTo(i<2?A:B);
            assertThat(row.get("line").intValue()).isEqualTo(5+i%2);
            assertThat(row.get("column").intValue()).isEqualTo(13);
            assertThat(row.get("test").booleanValue()).isFalse();
            assertThat(row.get("snippet").textValue()).isEqualTo(CALL_LINE);
            assertThat(row.get("proof").textValue()).contains("calls");
            assertThat(row.get("confidence").textValue()).isIn("EXACT","INFERRED");
        }
        var test=both.at("/sites/4");
        assertThat(test).isEqualTo(tests.at("/sites/0"));
        assertThat(test).isEqualTo(ordinary.at("/sites/6"));
        assertThat(test.get("test").booleanValue()).isTrue();
        assertThat(test.get("path").textValue()).isEqualTo(TEST);
        assertThat(test.get("caller").textValue()).isEqualTo("java.method:p.PayTest#check()");
        assertThat(test.get("line").intValue()).isEqualTo(4);
        assertThat(test.get("column").intValue()).isEqualTo(13);
    }

    @Test void exactCoordinatesBeforeLimitAndNoReadsFromExclusions() throws Exception {
        index();
        var args=request("both");
        args.put("limit",1);
        var first=key(A,5,13);
        args.put("known",Collections.nCopies(32,first));
        var next=check(args,5,1,3);
        assertThat(next.at("/sites/0/path").textValue()).isEqualTo(A);
        assertThat(next.at("/sites/0/line").intValue()).isEqualTo(6);
        args.put("known",Collections.nCopies(33,first));
        t.error(t.call(CALL,args),"invalid_request");
        args.put("known",List.of(first,key(A,6,13),key(B,7,13),key(B,5,14),key(SRC,5,13),key("missing",1,1)));
        var other=check(args,5,2,2);
        assertThat(other.at("/sites/0/path").textValue()).isEqualTo(B);
        assertThat(other.at("/sites/0/column").intValue()).isEqualTo(13);
        args.put("known",List.of(first,key(A,6,13),key(B,5,13),key(B,6,13),key(TEST,4,13)));
        var empty=check(args,5,5,0);
        assertThat(empty.get("sites").isArray()).isTrue();
        assertThat(check(request("both"),5,0,0).at("/sites/0/path").textValue()).isEqualTo(A);
    }

    @Test void unresolvedProductionEvidencePrecedesControllerFiltering() throws Exception {
        var path=t.root.resolve(SRC);
        Files.writeString(path,Files.readString(path).replace("Api.pay();","Api.pay(); Api.pay();"));
        index();
        var ordinary=t.request("id",TARGET,"verification","sites","scope","production");
        assertThat(ordinary.get("unresolvedCount").intValue()).as(ordinary.toString()).isPositive();
        for(String role:List.of("controller","both")) {
            var page=t.call(CALL,request(role));
            t.status(page,"checked_sites");
            assertThat(page.get("unresolvedCount")).isEqualTo(ordinary.get("unresolvedCount"));
            assertThat(page.get("roleCount").intValue()).isEqualTo(role.equals("controller")?4:5);
        }
        check(request("test"),1,0,0);
    }

    @Test void defaultAndMaximumPageLength() throws Exception {
        Files.writeString(t.root.resolve(TEST),Files.readString(t.root.resolve(TEST))
                .replace("        Api.pay();","        Api.pay();\n".repeat(52)));
        index();
        var args=request("test");
        var first=check(args,52,0,42);
        assertThat(first.at("/sites/9/line").intValue()).isEqualTo(13);
        args.put("maxBytes",32768);
        args.put("limit",50);
        var larger=check(args,52,0,2);
        assertThat(larger.at("/sites/49/line").intValue()).isEqualTo(53);
    }

    @Test void decoratedByteBoundaryAndNoSkippedOversizeRow() throws Exception {
        Files.writeString(t.root.resolve(A),Files.readString(t.root.resolve(A)).replace(CALL_LINE,CALL_LINE+" // "+"甲".repeat(350)));
        index();
        var args=request("both");
        args.put("limit",1);
        var first=check(args,5,0,4);
        int bytes=first.toString().getBytes(UTF_8).length;
        assertThat(bytes).isGreaterThan(1024);
        args.remove("limit");
        args.put("maxBytes",bytes);
        assertThat(check(args,5,0,4)).isEqualTo(first);
        args.put("maxBytes",bytes-1);
        t.error(t.call(CALL,args),"response_limit");
        args.put("known",List.of(key(A,5,13),key(A,6,13)));
        assertThat(check(args,5,2,0).at("/sites/0/path").textValue()).isEqualTo(B);
    }

    @Test void metadataOverflowWithoutSites() throws Exception {
        String name="x".repeat(400);
        Files.writeString(t.root.resolve(API),Files.readString(t.root.resolve(API)).replace("unused",name));
        index();
        var args=request("both");
        args.put("name",name);
        args.put("id","java.method:p.Api#"+name+"()");
        t.status(t.call(CALL,args),"no_sites");
        args.put("maxBytes",1024);
        t.error(t.call(CALL,args),"response_limit");
    }

    @Test void driftAndMalformedRequestsDoNotReturnFacts() throws Exception {
        index();
        var stale=request("test");
        stale.put("generation","other");
        t.error(t.call(CALL,stale),"evidence_unavailable");
        var missing=request("both");
        missing.put("id","java.method:p.Api#pay(long)");
        t.error(t.call(CALL,missing),"invalid_request");
        for(String role:List.of("tests","all","Controller"," test","both ")) {
            t.error(t.call(CALL,request(role)),"invalid_request");
        }
        for(var extra:Map.of("scope","all","inline",true,"verification","strict","references",true,
                "cursor","a","owner","Api","indexedRoute",true,"limit",51,"known",List.of(key("../a",1,1))).entrySet()) {
            var bad=request("test");
            bad.put(extra.getKey(),extra.getValue());
            t.error(t.call(CALL,bad),"invalid_request");
        }
        Files.writeString(t.root.resolve(B),"class Changed {}");
        var args=request("controller");
        args.put("limit",1);
        args.put("known",List.of(key(B,5,13),key(B,6,13)));
        t.error(t.call(CALL,args),"evidence_unavailable");
        check(request("test"),1,0,0);
        Files.writeString(t.root.resolve(API),"class Changed {}");
        t.error(t.call(CALL,request("test")),"evidence_unavailable");
    }

    @Test void schemaClosesEveryBranchAndTuple() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(stream);
            var branches=schema.at("/inputSchema/oneOf");
            assertThat(branches.size()).isEqualTo(4);
            for(var branch:branches) assertThat(branch.path("additionalProperties").asBoolean(true)).isFalse();
            for(int i=0;i<2;i++) {
                assertThat(branches.get(i).get("properties").has("known")).isFalse();
                assertThat(branches.get(i).get("properties").has("evidenceRole")).isFalse();
            }
            var role=branches.get(2);
            assertThat(role.get("required")).isEqualTo(t.mapper.valueToTree(List.of("name","id","verification","generation","evidenceRole")));
            assertThat(role.get("properties").size()).isEqualTo(8);
            assertThat(role.at("/properties/verification/enum").toString()).isEqualTo("[\"sites\"]");
            var inputs=schema.at("/inputSchema/properties");
            assertThat(inputs.at("/evidenceRole/enum").toString()).isEqualTo("[\"controller\",\"test\",\"both\"]");
            assertThat(inputs.at("/known/maxItems").intValue()).isEqualTo(32);
            var tuple=inputs.at("/known/items");
            assertThat(tuple.get("additionalProperties").booleanValue()).isFalse();
            assertThat(tuple.get("required").size()).isEqualTo(3);
            assertThat(tuple.at("/properties/path/maxLength").intValue()).isEqualTo(1024);
            for(String field:List.of("line","column")) {
                assertThat(tuple.get("properties").get(field).get("minimum").intValue()).isOne();
                assertThat(tuple.get("properties").get(field).get("type").textValue()).isEqualTo("integer");
            }
            for(String field:List.of("roleCount","excludedCount","omittedCount","unresolvedCount"))
                assertThat(schema.at("/outputSchema/properties/"+field+"/type").textValue()).isEqualTo("integer");
        }
    }
}
