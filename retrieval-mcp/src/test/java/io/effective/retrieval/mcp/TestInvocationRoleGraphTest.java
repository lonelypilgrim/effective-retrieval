package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class TestInvocationRoleGraphTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final Map<String,Object> args=new HashMap<>();
    @TempDir Path root;
    static final String MIX="        fake.pay(); subject.pay();";
    static final String SOURCE="""
            package p;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.BeforeEach;
            import org.mockito.Mock;
            import static org.mockito.Mockito.when;
            import static org.mockito.Mockito.mock;
            class PayTest {
                @Mock Api fake;
                Api field = new Api();
                @Test
                void check() {
                    Api subject = new Api();
            %s
                    when(fake.pay()).thenReturn(1);
                    Api second = mock(Api.class);
                    second.pay();
                    field.pay();
                }
                void helper() {
                    field.pay();
                }
                @BeforeEach
                void setup() {
                    field.pay();
                }
            }
            """;

    void publish(String body) throws Exception {
        t.temp=root;
        t.setup();
        Files.writeString(root.resolve(API),"package p; public class Api { public int pay() { return 1; } }");
        Files.writeString(root.resolve(SRC),"""
                package p;
                class PayController {
                    Api api;
                    void submit() {
                        api.pay();
                    }
                }
                """);
        Files.writeString(root.resolve(TEST),body);
        t.index();
        var baseline=t.request("id",TARGET,"verification","sites");
        t.status(baseline,"checked_sites");
        args.putAll(Map.of("name","pay","id",TARGET,"generation",baseline.get("generation").textValue(),
                "verification","sites","evidenceRole","test","serviceChange",true,"testRoles",true));
    }

    JsonNode page() {
        var answer=t.call(CALL,args);
        t.status(answer,"checked_sites");
        assertThat(answer.has("testRoles")).isFalse();
        assertThat(answer.path("execution").asText()).isEqualTo("unknown");
        assertThat(answer.path("dispatch").asText()).isEqualTo("unknown");
        assertThat(answer.path("coverage").asText()).isEqualTo("open");
        return answer;
    }

    @Test void repeatedCallerKeepsSeparateTokensAcrossMemoHits() throws Exception {
        publish(SOURCE.formatted(MIX));
        var first=page();
        assertThat(first.path("roleCount").asInt()).isEqualTo(7);
        assertThat(first.get("omittedCount").intValue()).isZero();
        var rows=first.get("sites");
        assertThat(rows.findValuesAsText("testRole")).containsExactly(
                "mock","exercise_candidate","stub","mock","unknown","fixture","fixture");
        assertThat(rows.findValuesAsText("testReason")).containsExactly(
                "mock_annotation","direct_construction","mockito_when","mock_factory","uncertain","helper","setup");
        assertThat(rows.findValuesAsText("kind")).containsExactly(
                "junit","junit","junit","junit","junit","test_source","test_source");
        assertThat(rows.findValuesAsText("line")).containsExactly("13","13","14","16","17","20","24");
        assertThat(rows.get(0).path("column").asInt()).isEqualTo(MIX.indexOf("pay")+1);
        assertThat(rows.get(1).path("column").asInt()).isEqualTo(MIX.lastIndexOf("pay")+1);
        for(int i=0;i<5;i++) {
            assertThat(rows.get(i).path("caller").asText()).isEqualTo("java.method:p.PayTest#check()");
            assertThat(rows.get(i).path("junitId").asText()).isEqualTo("test.junit.method:p.PayTest#check");
            assertThat(rows.get(i).path("callee").asText()).isEqualTo(TARGET);
        }
        assertThat(page()).isEqualTo(first);
        args.put("evidenceRole","both");
        var both=page();
        assertThat(both.path("roleCount").asInt()).isEqualTo(8);
        var controller=both.at("/sites/0");
        assertThat(controller.path("kind").asText()).isEqualTo("controller");
        assertThat(controller.has("testRole")).isFalse();
        assertThat(controller.has("testReason")).isFalse();
        for(int i=0;i<7;i++) assertThat(both.get("sites").get(i+1)).isEqualTo(rows.get(i));
        args.remove("testRoles");
        var legacy=page();
        assertThat(legacy.findValues("testRole")).isEmpty();
        assertThat(legacy.findValues("testReason")).isEmpty();
        for(var row:both.get("sites")) ((ObjectNode)row).remove(List.of("testRole","testReason"));
        assertThat(legacy).isEqualTo(both);
        args.put("testRoles",true);
        args.put("evidenceRole","test");
        assertThat(page()).isEqualTo(first);
    }

    @Test void exactUtf8PrefixIncludesBothLabels() throws Exception {
        publish(SOURCE.formatted(MIX+" // "+"東".repeat(160)));
        args.put("limit",1);
        var single=page();
        assertThat(single.at("/sites/0/testReason").asText()).isEqualTo("mock_annotation");
        assertThat(single.get("omittedCount").asInt()).isEqualTo(6);
        int bytes=single.toString().getBytes(UTF_8).length;
        assertThat(bytes).isGreaterThan(1024);
        args.remove("limit");
        args.put("maxBytes",bytes);
        assertThat(page()).isEqualTo(single);
        args.put("maxBytes",bytes-1);
        t.error(t.call(CALL,args),"response_limit");
        args.remove("testRoles");
        var smaller=page();
        assertThat(smaller.get("sites").size()).isOne();
        assertThat(smaller.findValues("testReason")).isEmpty();
        args.put("testRoles",true);
        args.put("maxBytes",32768);
        var all=page();
        args.put("maxBytes",all.toString().getBytes(UTF_8).length-1);
        var prefix=page();
        assertThat(prefix.path("truncated").asBoolean()).isTrue();
        assertThat(prefix.path("omittedCount").asInt()).isOne();
        assertThat(prefix.get("sites").size()).isEqualTo(6);
        for(int i=0;i<6;i++) assertThat(prefix.get("sites").get(i)).isEqualTo(all.get("sites").get(i));
    }

    @Test void noReuseAfterSourceOrGenerationChange() throws Exception {
        publish(SOURCE.formatted(MIX));
        var original=page();
        assertThat(original.at("/sites/1/testRole").asText()).isEqualTo("exercise_candidate");
        var old=args.put("generation","other");
        t.error(t.call(CALL,args),"evidence_unavailable");
        args.put("generation",old);
        assertThat(page()).isEqualTo(original);
        Files.writeString(root.resolve(TEST),SOURCE.formatted(MIX).replace("subject = new Api()","subject = mock(Api.class)"));
        t.error(t.call(CALL,args),"evidence_unavailable");
        t.index();
        var current=t.request("id",TARGET,"verification","sites");
        assertThat(current.get("generation").asText()).isNotEqualTo(old);
        args.put("generation",current.get("generation").asText());
        var changed=page();
        assertThat(changed.at("/sites/1/testRole").asText()).isEqualTo("mock");
        assertThat(changed.at("/sites/1/testReason").asText()).isEqualTo("mock_factory");
        assertThat(changed.at("/sites/1/column")).isEqualTo(original.at("/sites/1/column"));
    }

    @Test void rejectsNonBooleanAndIncompatibleRequests() throws Exception {
        publish(SOURCE.formatted(MIX));
        for(var value:Arrays.asList(false,"true",1,null,List.of(true),Map.of())) {
            args.put("testRoles",value);
            t.error(t.call(CALL,args),"invalid_request");
        }
        args.put("testRoles",true);
        for(String key:List.of("generation","serviceChange","name","id","verification","evidenceRole")) {
            var missing=new HashMap<>(args);
            missing.remove(key);
            t.error(t.call(CALL,missing),"invalid_request");
        }
        for(var entry:Map.of("evidenceRole","controller","known",List.of(),"serviceChange",false,
                "verification","indexed","indexedRoute",true,"inline",true,"references",true).entrySet()) {
            var incompatible=new HashMap<>(args);
            incompatible.put(entry.getKey(),entry.getValue());
            t.error(t.call(CALL,incompatible),"invalid_request");
        }
        t.error(t.request("testRoles",true),"invalid_request");
        assertThat(page().get("sites").size()).isEqualTo(7);
    }

    @Test void schemaOptInOnlyOnBatch() throws Exception {
        try(var in=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(in).get("inputSchema");
            assertThat(schema.at("/properties/testRoles/type").asText()).isEqualTo("boolean");
            assertThat(schema.at("/properties/testRoles/enum").toString()).isEqualTo("[true]");
            for(int i=0;i<3;i++) assertThat(schema.get("oneOf").get(i).get("properties").has("testRoles")).isFalse();
            assertThat(schema.at("/oneOf/3/properties").has("testRoles")).isTrue();
            assertThat(schema.at("/oneOf/3/required").toString()).doesNotContain("testRoles");
        }
    }
}
