package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class SourceRecoveryTest {
    static final String WEB="java.method:p.PayController#submit(Port)";
    static final String CHECK="java.method:p.PayTest#check()";
    static final String PORT="java.method:p.Port#pay()";
    static final String CONTRACT="src/main/java/p/Port.java";
    static final String LINE="  /* 😀 */ port.pay(); port.pay();";
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final Map<String,Object> args=new HashMap<>();
    @TempDir Path root;

    @BeforeEach void setup() throws Exception {
        t.temp=root;
        t.setup();
        write(CONTRACT,"public interface Port { void pay(); }");
        write(API,"public class Api implements Port { @Override public void pay() {} }");
        write(SRC,"class PayController {\n void submit(Port port) {\n"+LINE+"\n }\n}");
        write(TEST,"""
                import org.junit.jupiter.api.Test;
                import org.mockito.Mock;
                class PayTest {
                 @Mock Port port;
                 @Test
                 void check() {
                """+LINE+"\n }\n}");
    }

    void write(String path,String code) throws Exception {
        Files.writeString(root.resolve(path),"package p;\n"+code);
    }

    void publish(String... ids) throws Exception {
        t.index();
        var base=t.request("id",TARGET,"verification","sites");
        assertThat(base.has("generation")).as(base.toString()).isTrue();
        args.putAll(Map.of("name","pay","id",TARGET,"generation",base.get("generation").textValue(),
                "verification","sites","serviceChange",true,"evidenceRole","both","recoverFrom",List.of(ids)));
    }

    JsonNode read() {
        return t.call(CALL,args);
    }

    @Test void schemaOnlyAdmitsNominationsOnVerifiedBatch() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(stream);
            var input=schema.path("inputSchema");
            var option=input.at("/properties/recoverFrom");
            assertThat(option.path("type").asText()).isEqualTo("array");
            assertThat(option.path("minItems").asInt()).isOne();
            assertThat(option.path("maxItems").asInt()).isEqualTo(8);
            assertThat(option.path("uniqueItems").asBoolean()).isTrue();
            assertThat(option.at("/items/type").asText()).isEqualTo("string");
            for(int i=0;i<4;i++)
                assertThat(input.at("/oneOf/"+i+"/properties").has("recoverFrom")).isEqualTo(i==3);
            var output=schema.at("/outputSchema/properties/recovery");
            assertThat(output.path("type").asText()).isEqualTo("object");
            assertThat(output.path("required").size()).isEqualTo(5);
            assertThat(output.at("/properties/sites/maxItems").asInt()).isEqualTo(50);
        }
    }

    @Test void mixedRolesHaveExactSeparateProvenanceAndStableColumns() throws Exception {
        publish(CHECK,WEB);
        args.put("testRoles",true);
        args.put("explainDispatch",true);
        var page=read();
        t.status(page,"no_sites");
        assertThat(page.path("explainDispatch").booleanValue()).isTrue();
        assertThat(page.path("dispatch").textValue()).isEqualTo("unknown");
        assertThat(page.path("coverage").textValue()).isEqualTo("open");
        assertThat(page.path("execution").textValue()).isEqualTo("unknown");
        assertThat(page.path("untrusted").booleanValue()).isTrue();
        assertThat(page.at("/contracts/0/id").asText()).isEqualTo(PORT);
        assertThat(page.get("sites").size()).isZero();
        assertThat(page.get("roleCount").intValue()).isZero();
        assertThat(page.get("omittedCount").intValue()).isZero();
        assertThat(page.get("truncated").booleanValue()).isFalse();
        var recovery=page.path("recovery");
        assertThat(recovery.size()).isEqualTo(5);
        assertThat(recovery.get("nominated").intValue()).isEqualTo(2);
        assertThat(recovery.get("unsupported").intValue()).isZero();
        assertThat(recovery.get("total").intValue()).isEqualTo(4);
        assertThat(recovery.get("omitted").intValue()).isZero();
        var rows=recovery.get("sites");
        assertThat(rows.size()).isEqualTo(4);
        for(int i=0;i<4;i++) {
            boolean test=i>=2;
            int column=i%2==0?16:28;
            var expected=new HashMap<String,Object>(Map.of("caller",test?CHECK:WEB,"callee",PORT,
                    "origin","source","line",test?8:4,"column",column,"test",test,
                    "kind",test?"junit":"controller","path",test?TEST:SRC,"snippet",LINE));
            if (test) {
                expected.put("junitId","test.junit.method:p.PayTest#check");
                expected.put("testRole","mock");
                expected.put("testReason","mock_annotation");
            }
            assertThat(rows.get(i)).isEqualTo(t.mapper.<JsonNode>valueToTree(expected));
        }
        assertThat(page.toString()).doesNotContain("sourceRef","fileRef","cursor");
        assertThat(read()).isEqualTo(page);
        args.put("recoverFrom",List.of(WEB,CHECK));
        assertThat(read()).isEqualTo(page);
        args.remove("recoverFrom");
        var legacy=read();
        assertThat(legacy.has("recovery")).isFalse();
        assertThat(((com.fasterxml.jackson.databind.node.ObjectNode)page).<JsonNode>without("recovery")).isEqualTo(legacy);
    }

    @Test void onlyExplicitNominationsAndRequestedIntent() throws Exception {
        publish(CHECK);
        args.put("evidenceRole","test");
        var page=read();
        var rows=page.at("/recovery/sites");
        assertThat(rows.findValuesAsText("caller")).containsExactly(CHECK,CHECK);
        assertThat(rows.findValues("testRole")).isEmpty();
        assertThat(rows.findValues("testReason")).isEmpty();
        args.put("recoverFrom",List.of(WEB));
        t.error(read(),"evidence_unavailable");
        args.put("evidenceRole","controller");
        assertThat(read().at("/recovery/sites").findValuesAsText("caller")).containsExactly(WEB,WEB);
        args.put("testRoles",true);
        t.error(read(),"invalid_request");
        args.remove("testRoles");
        args.put("recoverFrom",List.of(WEB,CHECK));
        t.error(read(),"evidence_unavailable");
    }

    @Test void malformedNominationsAndModeCombinations() throws Exception {
        publish(WEB);
        for(Object bad:List.of(WEB,42,true,Map.of("id",WEB),List.of(),List.of(WEB,WEB),
                List.of(WEB,3),List.of(Map.of("path",SRC)),List.of(""),List.of("Pay.java"),
                List.of("java.method:p.*#submit()"),List.of("java.method:p.PayController#submit(*)"),
                List.of("port.pay();"),List.of("java.class:p.PayController"),List.of("file:///tmp/x"),
                java.util.stream.IntStream.range(0,9).mapToObj(i->"java.method:p.X#f"+i+"()").toList())) {
            args.put("recoverFrom",bad);
            t.error(read(),"invalid_request");
        }
        args.put("recoverFrom",List.of(WEB));
        for(String key:List.of("verification","generation","serviceChange","evidenceRole","id","name")) {
            Object old=args.remove(key);
            t.error(read(),"invalid_request");
            args.put(key,old);
        }
        args.put("known",List.of());
        t.error(read(),"invalid_request");
        args.remove("known");
        args.put("verification","strict");
        t.error(read(),"invalid_request");
        args.put("verification","indexed");
        t.error(read(),"invalid_request");
    }

    @Test void staleOrUnknownMemberFailsWholeBatch() throws Exception {
        publish(WEB,CHECK);
        var good=read();
        assertThat(good.at("/recovery/total").asInt()).isEqualTo(4);
        for(String id:List.of("java.method:q.PayController#submit(Port)","java.method:p.PayController#submit()",
                "java.method:p.PayTest#missing()")) {
            args.put("recoverFrom",List.of(WEB,id));
            t.error(read(),"evidence_unavailable");
        }
        args.put("recoverFrom",List.of(WEB,CHECK));
        var generation=args.put("generation","old");
        t.error(read(),"evidence_unavailable");
        args.put("generation",generation);
        assertThat(read()).isEqualTo(good);
        write(TEST,"class PayTest {}");
        t.error(read(),"evidence_unavailable");
        t.error(read(),"evidence_unavailable");
    }

    @Test void secondHardLinkInvalidatesWarmRequest() throws Exception {
        publish(WEB);
        assertThat(read().at("/recovery/total").asInt()).isEqualTo(2);
        Files.createLink(root.resolve("alias.java"),root.resolve(SRC));
        t.error(read(),"evidence_unavailable");
    }

    @Test void currentContractRequiredEvenWhenOtherTargetWouldSuffice() throws Exception {
        write(SRC,"class PayController { Api api; void submit() { api.pay(); api.pay(); } }");
        publish("java.method:p.PayController#submit()");
        assertThat(read().at("/recovery/sites").findValuesAsText("callee")).containsExactly(TARGET,TARGET);
        write(CONTRACT,"public interface Port { void other(); }");
        t.error(read(),"evidence_unavailable");
    }

    @Test void sourceOnlyBudgetIncludesUtf8AndCounters() throws Exception {
        write(SRC,"class PayController { void submit(Port port) {\n"+LINE+" // "+"東".repeat(250)+"\n} }");
        publish(WEB);
        args.put("limit",1);
        var first=read();
        t.status(first,"no_sites");
        assertThat(first.at("/recovery/sites").size()).isOne();
        assertThat(first.at("/recovery/omitted").intValue()).isOne();
        assertThat(first.get("truncated").booleanValue()).isFalse();
        int bytes=first.toString().getBytes(UTF_8).length;
        assertThat(bytes).isGreaterThan(1024);
        args.remove("limit");
        args.put("maxBytes",bytes-1);
        t.error(read(),"response_limit");
        args.put("maxBytes",bytes);
        assertThat(read()).isEqualTo(first);
        args.put("maxBytes",32768);
        var both=read();
        assertThat(both.at("/recovery/omitted").intValue()).isZero();
        args.put("maxBytes",both.toString().getBytes(UTF_8).length-1);
        assertThat(read()).isEqualTo(first);
    }

    @Test void verifiedGraphPrefixWinsEvenWhenOtherProofIsOffPage() throws Exception {
        write(SRC,"""
                class PayController {
                 Port port;
                 void submit() {
                  port.pay();
                  port.pay();
                  port.pay(); port.pay();
                 }
                }
                """);
        String id="java.method:p.PayController#submit()";
        publish(id);
        var full=read();
        t.status(full,"checked_sites");
        assertThat(full.path("sites").findValuesAsText("line")).containsExactly("5","6");
        assertThat(full.at("/recovery/sites").findValuesAsText("line")).containsExactly("7","7");
        assertThat(full.at("/recovery/sites").findValuesAsText("column")).containsExactly("8","20");
        args.put("limit",1);
        var first=read();
        assertThat(first.at("/sites/0")).isEqualTo(full.at("/sites/0"));
        assertThat(first.get("roleCount").intValue()).isEqualTo(2);
        assertThat(first.get("omittedCount").intValue()).isOne();
        assertThat(first.get("truncated").booleanValue()).isTrue();
        assertThat(first.at("/recovery/total").intValue()).isEqualTo(2);
        assertThat(first.at("/recovery/omitted").intValue()).isEqualTo(2);
        assertThat(first.at("/recovery/unsupported").intValue()).isZero();
        assertThat(first.at("/recovery/sites").size()).isZero();
        args.put("limit",3);
        var three=read();
        assertThat(three.path("sites")).isEqualTo(full.path("sites"));
        assertThat(three.at("/recovery/sites").size()).isOne();
        assertThat(three.at("/recovery/omitted").intValue()).isOne();
        assertThat(three.get("truncated").booleanValue()).isFalse();
        args.remove("limit");
        args.put("maxBytes",three.toString().getBytes(UTF_8).length-1);
        var graph=read();
        assertThat(graph.get("sites")).isEqualTo(full.get("sites"));
        assertThat(graph.at("/recovery/omitted").intValue()).isEqualTo(2);
    }

    @Test void exactDuplicateAndNonControllerCountAsUnsupported() throws Exception {
        write(SRC,"""
                class PayController {
                 Api api;
                 void go() { api.pay(); }
                }
                """);
        write("src/main/java/p/Worker.java","class Worker { Api api; void go() { api.pay(); api.pay(); } }");
        publish("java.method:p.PayController#go()","java.method:p.Worker#go()");
        var answer=read();
        t.status(answer,"checked_sites");
        assertThat(answer.path("sites").size()).isOne();
        assertThat(answer.at("/recovery/nominated").intValue()).isEqualTo(2);
        assertThat(answer.at("/recovery/unsupported").intValue()).isEqualTo(2);
        assertThat(answer.at("/recovery/total").intValue()).isZero();
        assertThat(answer.at("/recovery/omitted").intValue()).isZero();
        assertThat(answer.at("/recovery/sites").size()).isZero();
    }

    @Test void exactly128NewPositionsAcrossCallersRemainCountedBehindLimit() throws Exception {
        String line=" port.pay();".repeat(64);
        write(SRC,"class PayController { Port port; void submit() {\n"+line+"\n} }");
        write(TEST,"class PayTest { Port port; void check() {\n"+line+"\n} }");
        publish(CHECK,"java.method:p.PayController#submit()");
        args.put("limit",1);
        var page=read();
        t.status(page,"no_sites");
        assertThat(page.at("/recovery/total").intValue()).isEqualTo(128);
        assertThat(page.at("/recovery/omitted").intValue()).isEqualTo(127);
        assertThat(page.at("/recovery/unsupported").intValue()).isZero();
        assertThat(page.at("/recovery/sites/0/column").intValue()).isEqualTo(7);
        assertThat(page.at("/recovery/sites/0/snippet").textValue()).isEqualTo(line);
    }

    @Test void overflowAcrossNominationsRefusesWholeReadBeforePaging() throws Exception {
        write(SRC,"class PayController { Port port; void submit() {\n"+" port.pay();".repeat(65)+"\n} }");
        write(TEST,"class PayTest { Port port; void check() {\n"+" port.pay();".repeat(64)+"\n} }");
        publish(CHECK,"java.method:p.PayController#submit()");
        args.put("limit",1);
        t.error(read(),"evidence_unavailable");
        args.put("recoverFrom",List.of(CHECK));
        var valid=read();
        assertThat(valid.at("/recovery/total").intValue()).isEqualTo(64);
        assertThat(valid.at("/recovery/omitted").intValue()).isEqualTo(63);
    }

    @Test void testIntentWithoutProofRemainsUnknown() throws Exception {
        write(TEST,"""
                import org.junit.jupiter.api.Test;
                class PayTest {
                 Port port;
                 @Test void check() {
                  port.pay(); port.pay();
                 }
                }
                """);
        publish(CHECK);
        args.put("testRoles",true);
        var rows=read().at("/recovery/sites");
        assertThat(rows.findValuesAsText("kind")).containsExactly("junit","junit");
        assertThat(rows.findValuesAsText("testRole")).containsExactly("unknown","unknown");
        assertThat(rows.findValuesAsText("testReason")).containsExactly("uncertain","uncertain");
    }

    @Test void mappedMethodSharesExistingRoleAndOperation() throws Exception {
        write(SRC,"""
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.PostMapping;
                @RestController
                class PayHandler {
                 Port port;
                 @PostMapping("/pay")
                 public void submit() {
                  port.pay();
                  port.pay(); port.pay();
                 }
                }
                """);
        publish("java.method:p.PayHandler#submit()");
        var page=read();
        var graph=page.at("/sites/0");
        assertThat(graph.path("mapping").asText()).isEqualTo("org.springframework.web.bind.annotation.PostMapping");
        assertThat(graph.at("/operation/patterns/0").asText()).isEqualTo("/pay");
        var rows=page.at("/recovery/sites");
        assertThat(rows.size()).isEqualTo(2);
        for(var row:rows) {
            assertThat(row.get("mapping")).isEqualTo(graph.get("mapping"));
            assertThat(row.get("operation")).isEqualTo(graph.get("operation"));
            assertThat(row.get("kind").asText()).isEqualTo("controller");
            assertThat(row.has("testRole")).isFalse();
        }
    }

    @Test void dispatchSupplementChangesOnlyTheSelectedTargets() throws Exception {
        write("src/main/java/p/Alpha.java","interface Alpha { void pay(); }");
        write(API,"class Api implements Port, Alpha { @Override public void pay() {} }");
        write(SRC,"""
                class PayController {
                 Alpha other;
                 Api impl;
                 void submit(Port port) {
                  port.pay(); port.pay();
                  impl.pay(); impl.pay();
                  other.pay(); other.pay();
                 }
                }
                """);
        publish(WEB);
        var legacy=read();
        assertThat(legacy.path("contracts").findValuesAsText("id")).containsExactly(PORT);
        assertThat(legacy.at("/recovery/sites").findValuesAsText("callee")).containsExactly(TARGET,TARGET,PORT,PORT);
        args.put("explainDispatch",true);
        var extended=read();
        String alpha="java.method:p.Alpha#pay()";
        assertThat(extended.path("contracts").findValuesAsText("id")).containsExactly(alpha,PORT);
        var rows=extended.at("/recovery/sites");
        assertThat(rows.findValuesAsText("callee")).containsExactly(alpha,alpha,TARGET,TARGET,PORT,PORT);
        assertThat(rows.findValuesAsText("line")).containsExactly("8","8","7","7","6","6");
        assertThat(rows.toString()).doesNotContain("provenance","injection","alternatives","override","proof");
    }

    @Test void confusableReceiverCannotBorrowTheFieldType() throws Exception {
        write(SRC,"""
                class PayController {
                 Port port;
                 Wrong pоrt;
                 void submit() {
                  pоrt.pay(); pоrt.pay();
                 }
                }
                """);
        publish("java.method:p.PayController#submit()");
        var page=read();
        t.status(page,"no_sites");
        assertThat(page.at("/recovery/unsupported").intValue()).isOne();
        assertThat(page.at("/recovery/total").intValue()).isZero();
        assertThat(page.at("/recovery/sites").size()).isZero();
    }

    @Test void smallerSourceRowCanUseSpaceAfterGraphPrefix() throws Exception {
        write(SRC,"class PayController { Port port; void go() {\n port.pay();\n port.pay(); //"+
                "東".repeat(600)+"\n port.pay(); port.pay();\n} }");
        publish("java.method:p.PayController#go()");
        args.put("maxBytes",2000);
        var page=read();
        t.status(page,"checked_sites");
        assertThat(page.get("roleCount").intValue()).isEqualTo(2);
        assertThat(page.get("omittedCount").intValue()).isOne();
        assertThat(page.get("truncated").booleanValue()).isTrue();
        assertThat(page.get("sites").findValuesAsText("line")).containsExactly("3");
        assertThat(page.at("/recovery/total").intValue()).isEqualTo(2);
        assertThat(page.at("/recovery/sites").findValuesAsText("line")).containsExactly("5","5");
        assertThat(page.at("/recovery/omitted").intValue()).isZero();
    }
}
