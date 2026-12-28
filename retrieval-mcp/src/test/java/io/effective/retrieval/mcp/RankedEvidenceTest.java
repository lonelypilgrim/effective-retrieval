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
class RankedEvidenceTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final Map<String,Object> args=new HashMap<>();

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        String calls=String.join("\n        ",Collections.nCopies(2,"Api.pay(); // "+"東".repeat(200)));
        Files.writeString(root.resolve(SRC),"""
                package p;
                import org.springframework.web.bind.annotation.PostMapping;
                class PayController {
                    void basic() {
                        %s
                    }
                    @PostMapping("/pay")
                    void submit() {
                        %s
                    }
                }
                """.formatted(calls,calls));
        Files.writeString(root.resolve(TEST),"""
                package p;
                import org.junit.jupiter.api.Test;
                class PayTest {
                    void helper() {
                        %s
                    }
                    @Test
                    void verify() {
                        %s
                    }
                }
                """.formatted(calls,calls));
        t.index();
        var generation=t.request("id",TARGET,"verification","sites").get("generation").textValue();
        args.putAll(Map.of("name","pay","id",TARGET,"verification","sites","generation",generation,
                "evidenceRole","both","serviceChange",true,"maxBytes",32768));
    }

    JsonNode read() {
        var page=t.call(CALL,args);
        t.status(page,"checked_sites");
        assertThat(page.toString()).doesNotContain("sourceRole","sourceRef","fileRef");
        assertThat(page.get("unresolvedCount").intValue()).isZero();
        assertThat(page.get("roleCount").intValue()).isEqualTo(8);
        return page;
    }

    int bytes(JsonNode page) { return page.toString().getBytes(UTF_8).length; }

    @Test void qualityAtTwoAndEqualSetSavings() {
        var legacy=read();
        assertThat(legacy.has("ranked")).isFalse();
        assertThat(legacy.has("offset")).isFalse();
        assertThat(legacy.has("cursor")).isFalse();
        var expected=new ArrayList<JsonNode>();
        for(var site:legacy.get("sites")) {
            ObjectNode compact=site.deepCopy();
            assertThat(compact.remove("snippet").asText()).contains("東".repeat(200));
            expected.add(compact);
        }
        assertThat(expected).hasSize(8);
        assertThat(expected.get(0).has("mapping")).isFalse();
        assertThat(expected.get(1).path("kind").asText()).isEqualTo("test_source");
        args.put("ranked",true);
        var all=read();
        assertThat(all.get("sites")).containsExactlyElementsOf(List.of(expected.get(4),expected.get(5),
                expected.get(6),expected.get(7),expected.get(0),expected.get(1),expected.get(2),expected.get(3)));
        assertThat(all.at("/sites/0/mapping").asText()).endsWith(".PostMapping");
        assertThat(all.at("/sites/1/junitId").asText()).isEqualTo("test.junit.method:p.PayTest#verify");
        assertThat(bytes(all)).isLessThan(bytes(legacy));
        System.out.printf("SC-001 eight sites, UTF-8 bytes legacy=%d ranked=%d%n",bytes(legacy),bytes(all));
        assertThat(all.get("truncated").booleanValue()).isFalse();
        assertThat(all.get("ranked").booleanValue()).isTrue();
        assertThat(all.has("cursor")).isFalse();
        args.remove("ranked");
        assertThat(read()).isEqualTo(legacy);
    }

    @Test void splitProofGroupsReplayInGlobalOrderWithOptionalMetadata() {
        args.putAll(Map.of("ranked",true,"testRoles",true,"explainDispatch",true));
        var full=read();
        assertThat(full.get("explainDispatch").booleanValue()).isTrue();
        assertThat(full.findValues("testRole")).hasSize(4);
        assertThat(full.findValues("testReason")).hasSize(4);
        for(int limit:List.of(1,2,3,50)) {
            args.put("limit",limit);
            args.remove("cursor");
            for(int offset=0;offset<8;offset+=limit) {
                var page=read();
                assertThat(read()).isEqualTo(page);
                assertThat(page.get("offset").intValue()).isEqualTo(offset);
                int n=Math.min(8-offset,limit);
                assertThat(page.get("sites").size()).isEqualTo(n);
                for(int i=0;i<n;i++) assertThat(page.get("sites").get(i)).isEqualTo(full.get("sites").get(i+offset));
                assertThat(page.get("omittedCount").intValue()).isEqualTo(8-offset-n);
                assertThat(page.get("truncated").booleanValue()).isEqualTo(offset+n<8);
                assertThat(page.has("cursor")).isEqualTo(offset+n<8);
                if(page.has("cursor")) {
                    var cursor=page.get("cursor").textValue();
                    assertThat(cursor).matches((offset+n)+"\\.[0-9a-f]{32}");
                    args.put("cursor",cursor);
                }
            }
        }
    }

    @Test void exactByteBoundaryAndRollbackToLastDeliveredRow() {
        args.putAll(Map.of("ranked",true,"limit",1,"testRoles",true,"explainDispatch",true));
        var first=read();
        int size=bytes(first);
        assertThat(size).isGreaterThan(1024);
        args.put("maxBytes",size-1);
        t.error(t.call(CALL,args),"response_limit");
        args.put("maxBytes",size);
        args.remove("limit");
        var prefix=read();
        assertThat(bytes(prefix)).isEqualTo(size);
        assertThat(prefix.get("sites")).isEqualTo(first.get("sites"));
        assertThat(prefix.get("omittedCount").intValue()).isEqualTo(7);
        assertThat(prefix.get("cursor").asText()).startsWith("1.").isNotEqualTo(first.get("cursor").asText());
        args.put("cursor",prefix.get("cursor").asText());
        t.error(t.call(CALL,args),"response_limit");
        args.remove("cursor");
        args.put("maxBytes",32768);
        var all=read();
        args.put("maxBytes",bytes(all)-1);
        var seven=read();
        assertThat(seven.get("omittedCount").intValue()).isOne();
        assertThat(seven.get("sites").size()).isEqualTo(7);
        args.put("cursor",seven.get("cursor").asText());
        var last=read();
        assertThat(last.get("offset").intValue()).isEqualTo(7);
        assertThat(last.at("/sites/0")).isEqualTo(all.at("/sites/7"));
        assertThat(last.has("cursor")).isFalse();
    }

    @Test void settingsAndCursorAreExactAndSourcesStayCurrent() throws Exception {
        args.putAll(Map.of("ranked",true,"limit",1));
        args.remove("maxBytes");
        String cursor=read().get("cursor").asText();
        args.put("cursor",cursor);
        for(var change:Map.of("limit",2,"maxBytes",8192,"testRoles",true,"explainDispatch",true,
                "evidenceRole","test","id","java.method:p.Api#pay(int)").entrySet()) {
            var bad=new HashMap<>(args);
            bad.put(change.getKey(),change.getValue());
            t.error(t.call(CALL,bad),"invalid_cursor");
        }
        for(String value:List.of("garbage","0"+cursor,"2"+cursor.substring(1),"99999999"+cursor.substring(1),
                cursor.substring(0,33)+(cursor.endsWith("0")?"1":"0"))) {
            args.put("cursor",value);
            t.error(t.call(CALL,args),"invalid_cursor");
        }
        args.put("cursor",cursor);
        assertThat(read().get("offset").intValue()).isOne();
        Files.delete(t.root.resolve(TEST));
        t.error(t.call(CALL,args),"evidence_unavailable");
    }

    @Test void onlyExplicitTrueAndVerifiedBatchAreEligible() {
        for(Object value:Arrays.asList(null,false,"true",1,List.of(true))) {
            args.put("ranked",value);
            t.error(t.call(CALL,args),"invalid_request");
        }
        args.put("ranked",true);
        for(var option:Map.of("known",List.of(),"recoverFrom",List.of(TARGET),"references",true,
                "inline",true,"verification","strict","scope","all","cursor",42).entrySet()) {
            var bad=new HashMap<>(args);
            bad.put(option.getKey(),option.getValue());
            t.error(t.call(CALL,bad),"invalid_request");
        }
        args.remove("serviceChange");
        t.error(t.call(CALL,args),"invalid_request");
        args.remove("evidenceRole");
        args.remove("generation");
        t.error(t.call(CALL,args),"invalid_request");
    }

    @Test void identicalPublicationCopiedToForeignRootCannotContinue(@TempDir Path other) throws Exception {
        args.putAll(Map.of("ranked",true,"limit",1));
        var first=read();
        try(var paths=Files.walk(t.root)) {
            for(Path source:paths.toList()) {
                if(!source.equals(t.root)) Files.copy(source,other.resolve(t.root.relativize(source)),StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        var foreign=new AgentCallerCatalogTest();
        foreign.root=other.toRealPath();
        foreign.g=foreign.start(NAMES);
        var local=foreign.call(CALL,args);
        foreign.status(local,"checked_sites");
        assertThat(local.get("sites")).isEqualTo(first.get("sites"));
        assertThat(local.get("cursor")).isNotEqualTo(first.get("cursor"));
        args.put("cursor",first.get("cursor").asText());
        foreign.error(foreign.call(CALL,args),"invalid_cursor");
        assertThat(read().get("offset").intValue()).isOne();
    }

    @Test void repeatedIndistinguishableExpressionsStayUnresolved() throws Exception {
        Files.writeString(t.root.resolve(SRC),"package p; class PayController { void call() { Api.pay(); Api.pay(); } }");
        t.index();
        args.put("generation",t.request("id",TARGET,"verification","sites").get("generation").textValue());
        args.put("evidenceRole","controller");
        var legacy=t.call(CALL,args);
        t.status(legacy,"no_sites");
        assertThat(legacy.get("unresolvedCount").intValue()).isEqualTo(2);
        args.put("ranked",true);
        var ranked=t.call(CALL,args);
        t.status(ranked,"no_sites");
        assertThat(ranked.get("unresolvedCount")).isEqualTo(legacy.get("unresolvedCount"));
        assertThat(ranked.get("sites").size()).isZero();
        assertThat(ranked.has("cursor")).isFalse();
    }
}
