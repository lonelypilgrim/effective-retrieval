package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class ServiceChangeTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    @TempDir Path root;
    final Map<String,Object> args=new HashMap<>();

    void index(String body) throws Exception {
        t.temp=root;
        t.setup();
        Files.writeString(root.resolve(SRC),"package p;\nclass PayController {\n void submit() {\n"+body+"\n }\n}\n");
        t.index();
        var ordinary=t.request("id",TARGET,"verification","sites");
        t.status(ordinary,"checked_sites");
        assertThat(ordinary.has("contracts")).isFalse();
        args.putAll(Map.of("serviceChange",true,"name","pay","id",TARGET,"generation",ordinary.get("generation").textValue(),
                "verification","sites","evidenceRole","controller"));
    }

    @Test void schemaSeparatesBatchFromKnownAndStandardSelectors() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(stream);
            var input=schema.get("inputSchema");
            var branches=input.get("oneOf");
            assertThat(branches.size()).isEqualTo(4);
            for(int i=0;i<3;i++) {
                assertThat(branches.get(i).get("properties").has("serviceChange")).isFalse();
                assertThat(branches.get(i).get("properties").has("witness")).isFalse();
                assertThat(branches.get(i).get("additionalProperties").booleanValue()).isFalse();
            }
            var batch=branches.get(3);
            assertThat(batch.get("additionalProperties").booleanValue()).isFalse();
            assertThat(batch.get("required").toString()).isEqualTo("[\"name\",\"id\",\"verification\",\"generation\",\"evidenceRole\",\"serviceChange\"]");
            assertThat(batch.get("properties").properties().stream().map(Map.Entry::getKey).toList())
                    .containsExactlyInAnyOrder("name","id","verification","generation","evidenceRole","serviceChange","testRoles","explainDispatch","recoverFrom","ranked","witness","cursor","limit","maxBytes");
            for(String key:List.of("name","id","verification")) {
                assertThat(batch.get("properties").get(key)).isEqualTo(branches.get(2).get("properties").get(key));
            }
            assertThat(input.at("/properties/serviceChange/type").asText()).isEqualTo("boolean");
            assertThat(input.at("/properties/serviceChange/enum").toString()).isEqualTo("[true]");
            var output=schema.at("/outputSchema/properties");
            assertThat(input.at("/properties/witness/enum").toString()).isEqualTo("[true]");
            assertThat(output.at("/witness/enum").toString()).isEqualTo("[true]");
            var site=output.at("/sites/items/properties");
            assertThat(site.at("/lineHash/pattern").asText()).isEqualTo("^[0-9a-f]{64}$");
            assertThat(site.at("/proofCount/minimum").intValue()).isOne();
            assertThat(site.at("/proofCount/maximum").intValue()).isEqualTo(10000);
            assertThat(output.at("/contracts/type").asText()).isEqualTo("array");
            assertThat(output.at("/contracts/maxItems").asInt()).isEqualTo(8);
            assertThat(output.at("/serviceChange/type").asText()).isEqualTo("boolean");
            for(String key:List.of("unsupportedOverrideCount","omittedContractCount")) {
                assertThat(output.get(key).get("type").textValue()).isEqualTo("integer");
                assertThat(output.get(key).get("minimum").intValue()).isZero();
            }
        }
    }

    @Test void deniesMixedSelectorsAndInvalidBounds() throws Exception {
        index("  Api.pay();");
        for(String required:List.of("generation","verification","evidenceRole","id","name")) {
            var bad=new HashMap<>(args);
            bad.remove(required);
            t.error(t.call(CALL,bad),"invalid_request");
        }
        for(var flag:Map.of("known",List.of(),"scope","production","references",true,"inline",true,
                "indexedRoute",true,"cursor","next","owner","Api","contracts",List.of(),"signature","pay()").entrySet()) {
            var bad=new HashMap<>(args);
            bad.put(flag.getKey(),flag.getValue());
            t.error(t.call(CALL,bad),"invalid_request");
        }
        for(var entry:Map.of("serviceChange",List.of(false,1,"true"),"verification",List.of("strict","indexed"),
                "limit",List.of(0,51,1.5),"maxBytes",List.of(1023,32769),"evidenceRole",List.of("tests","all"),
                "id",List.of("java.method:p.Api#unused()", "java.method:p.Api#pay(long)")).entrySet()) {
            for(var value:entry.getValue()) {
                var bad=new HashMap<>(args);
                bad.put(entry.getKey(),value);
                t.error(t.mapper.valueToTree(t.g.invokeBounded(CALL,bad)),"invalid_request");
            }
        }
    }

    @Test void decoratedUtf8BudgetIncludesCountsAndRoleMetadata() throws Exception {
        index(("  Api.pay(); // "+"東".repeat(100)+"\n").repeat(4));
        args.put("limit",1);
        var first=t.call(CALL,args);
        t.status(first,"checked_sites");
        int size=first.toString().getBytes(UTF_8).length;
        assertThat(size).isGreaterThan(1024);
        assertThat(size-first.toString().length()).isEqualTo(200);
        args.remove("limit");
        args.put("maxBytes",size-1);
        t.error(t.call(CALL,args),"response_limit");
        args.put("maxBytes",size);
        assertThat(t.call(CALL,args)).isEqualTo(first);
        args.put("maxBytes",32768);
        var all=t.call(CALL,args);
        assertThat(all.get("sites").size()).isEqualTo(4);
        assertThat(all.get("truncated").booleanValue()).isFalse();
        args.put("maxBytes",all.toString().getBytes(UTF_8).length-1);
        var prefix=t.call(CALL,args);
        assertThat(prefix.get("roleCount").intValue()).isEqualTo(4);
        assertThat(prefix.get("omittedCount").intValue()).isOne();
        assertThat(prefix.get("truncated").booleanValue()).isTrue();
        assertThat(prefix.get("sites").size()).isEqualTo(3);
        for(int i=0;i<3;i++) assertThat(prefix.get("sites").get(i)).isEqualTo(all.get("sites").get(i));
    }

    @Test void scopeDoesNotReadUnrelatedStaleCallers() throws Exception {
        index("  Api.pay();");
        var page=t.call(CALL,args);
        t.status(page,"checked_sites");
        assertThat(page.get("contracts").size()).isZero();
        assertThat(page.get("serviceChange").booleanValue()).isTrue();
        assertThat(page.get("evidenceRole").textValue()).isEqualTo("controller");
        assertThat(page.get("roleCount").intValue()).isOne();
        assertThat(page.get("unresolvedCount").intValue()).isZero();
        assertThat(page.get("omittedContractCount").intValue()).isZero();
        assertThat(page.get("unsupportedOverrideCount").intValue()).isZero();
        assertThat(page.get("resolution").textValue()).isEqualTo("indexed");
        assertThat(page.get("indexedComplete").booleanValue()).isFalse();
        assertThat(page.get("currentComplete").textValue()).isEqualTo("unknown");
        assertThat(page.get("untrusted").booleanValue()).isTrue();
        assertThat(page.get("execution").textValue()).isEqualTo("unknown");
        assertThat(page.get("dispatch").textValue()).isEqualTo("unknown");
        assertThat(page.get("coverage").textValue()).isEqualTo("open");
        assertThat(page.toString()).doesNotContain("sourceRef","fileRef","cursor","excludedCount");
        Files.writeString(root.resolve(TEST),"class Changed {}");
        assertThat(t.call(CALL,args)).isEqualTo(page);
        args.put("evidenceRole","both");
        t.error(t.call(CALL,args),"evidence_unavailable");
        args.put("name","unused");
        args.put("id","java.method:p.Api#unused()");
        var empty=t.call(CALL,args);
        t.status(empty,"no_sites");
        assertThat(empty.get("roleCount").intValue()).isZero();
        assertThat(empty.get("sites").size()).isZero();
        assertThat(empty.get("truncated").booleanValue()).isFalse();
    }

    @Test void exactTestIdentityRequiresTheResolvedAnnotationOnTheCaller() throws Exception {
        t.temp=root;
        t.setup();
        Files.writeString(root.resolve(TEST),"""
                package p;
                import org.junit.jupiter.api.Test;
                class PayTest {
                    @Test
                    void check() {
                        Api.pay();
                    }
                    void helper() {
                        Api.pay();
                    }
                    @other.Test
                    void lookalike() {
                        Api.pay();
                    }
                }
                """);
        t.index();
        var generation=t.request("id",TARGET,"verification","sites").get("generation").textValue();
        var request=Map.<String,Object>of("name","pay","id",TARGET,"verification","sites","generation",generation,
                "evidenceRole","test","serviceChange",true);
        var cold=t.call(CALL,request);
        t.status(cold,"checked_sites");
        assertThat(cold.get("roleCount").intValue()).isEqualTo(3);
        var rows=cold.get("sites");
        assertThat(rows.findValuesAsText("kind")).containsExactly("junit","test_source","test_source");
        assertThat(rows.findValuesAsText("junitId")).containsExactly("test.junit.method:p.PayTest#check");
        assertThat(rows.findValuesAsText("caller")).containsExactly("java.method:p.PayTest#check()",
                "java.method:p.PayTest#helper()","java.method:p.PayTest#lookalike()");
        assertThat(rows.findValuesAsText("test")).containsExactly("true","true","true");
        assertThat(rows.findValues("mapping")).isEmpty();
        assertThat(rows.findValues("operation")).isEmpty();
        assertThat(t.call(CALL,request)).isEqualTo(cold);
        Files.writeString(root.resolve(TEST),"class PayTest {}");
        t.error(t.call(CALL,request),"evidence_unavailable");
    }
}
