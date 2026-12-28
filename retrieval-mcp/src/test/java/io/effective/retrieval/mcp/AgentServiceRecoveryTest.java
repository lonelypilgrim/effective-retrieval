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
class AgentServiceRecoveryTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final Map<String,Object> SITE=Map.of("name","listAll","line",6,"path","impl/src/main/java/p/Books.java");
    static final Map<String,Object> GET=Map.of("route","/items/new","verb","GET");
    static final List<String> FLAGS=List.of("compact","investigation","evidencePaths");

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",ConcretePathsTest.SINGLE.replace("Direct","Books")
                .replace("/flow","/items/new").replace("port.run","port.listAll"));
        t.write("impl","Books",ConcretePathsTest.DIRECT.replace("Direct","Books").replace("run()","listAll()"));
        t.write("impl","Names","public class Names { public void listAll() {} public void listAll(int i) {} }");
    }
    JsonNode denied(Map<String,Object> args) throws Exception {
        var page=t.call(args);
        t.refused(page,"invalid_request");
        assertThat(page.has("generation")).isFalse();
        assertThat(page.toString()).doesNotContain("Books","listAll","private","/items/","sourceRef","fileRef","phase");
        assertThat(page.path("next").asText()).hasSizeLessThanOrEqualTo(160);
        assertThat(t.mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(512);
        assertThat(t.call(args)).isEqualTo(page);
        return page;
    }

    @Test void retryBothNewRequestsOnce() throws Exception {
        t.index();
        for(var original:List.of(GET,SITE)) {
            var request=new HashMap<>(original);
            if (original==GET) {
                request.put("compact",true);
                request.put("evidencePaths",true);
            } else request.put("investigation",true);
            var before=Map.copyOf(request);
            var advice=denied(request);
            assertThat(before).isEqualTo(request);
            assertThat(advice.path("remove").size()).isEqualTo(original==GET?2:1);
            for(var name:advice.get("remove")) request.remove(name.textValue());
            assertThat(request).isEqualTo(original);
            var reply=t.call(request);
            t.status(reply,"candidates");
            assertThat(reply.has("remove")).isFalse();
            assertThat(reply.path("candidates").size()).isOne();
            var row=reply.at("/candidates/0");
            var http=original==GET?reply:row;
            assertThat(http.path("route").textValue()).isEqualTo("/items/new");
            assertThat(http.path("verb").textValue()).isEqualTo("GET");
            assertThat(http.at("/handler/name").textValue()).isEqualTo("serve");
            assertThat(http.at("/handler/line").intValue()).isEqualTo(8);
            assertThat(row.at("/call/line").intValue()).isEqualTo(9);
            assertThat(row.at("/implementation/name").asText()).isEqualTo("listAll");
            assertThat(row.at("/implementation/line").intValue()).isEqualTo(6);
            assertThat(row.at("/paths/0/operation/name").asText()).isEqualTo("fetch");
            assertThat(row.at("/paths/0/operation/line").intValue()).isEqualTo(7);
            assertThat(row.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
            if (original==SITE) assertThat(row.at("/paths/0/answer/table").asText()).isEqualTo("logs");
            assertThat(t.mapper.writeValueAsBytes(reply).length).isLessThanOrEqualTo(original==GET?32768:6144);
        }
    }

    @Test void maximalOfferBeforeAnySourceRead() throws Exception {
        t.start(TOOL);
        for (var original:List.of(GET,SITE,Map.<String,Object>of("id","java.method:p.Books#listAll()"))) {
            var request=new LinkedHashMap<>(original);
            request.put("verification","strict");
            for (String key:FLAGS.reversed()) request.put(key,true);
            var advice=denied(request);
            assertThat(advice.get("remove")).isEqualTo(t.mapper.valueToTree(FLAGS));
            assertThat(advice.path("next").asText()).containsIgnoringCase("remove");
            assertThat(advice.size()).isEqualTo(4);
            request.keySet().removeAll(FLAGS);
            t.refused(t.call(request),"evidence_unavailable");
        }
    }

    @Test void noRepairFromBrokenSelectorsOrUntrustedKeys() throws Exception {
        t.start(TOOL);
        for(var original:List.of(GET,SITE)) {
            for(var fields:List.of(Map.of("private","secret"),Map.of("verification","sites"),
                    Map.of("compact","true"),Map.of("name","!"),Map.of("line",0),Map.of("verification","indexed"),
                    Map.of("path","../private"),Map.of("verb","get"),Map.of("route","private"))) {
                var request=new HashMap<>(original);
                for(String k:FLAGS) request.put(k,true);
                request.putAll(fields);
                assertThat(denied(request).has("remove")).isFalse();
            }
            for(String field:original.keySet()) {
                var request=new HashMap<>(original);
                for(String k:FLAGS) request.put(k,true);
                request.remove(field);
                assertThat(denied(request).has("remove")).isFalse();
            }
        }
        var mixed=new HashMap<>(GET);
        mixed.putAll(SITE);
        mixed.put("investigation",true);
        assertThat(denied(mixed).has("remove")).isFalse();
        assertThat(denied(Map.of("id","private","compact",false)).has("remove")).isFalse();
        assertThat(denied(Map.of("verb","GET","investigation",true)).path("next").asText()).contains("route");
    }

    @Test void staleRetryRemainsOpaque() throws Exception {
        t.index();
        var request=new HashMap<>(SITE);
        request.put("investigation",false);
        var advice=denied(request);
        assertThat(advice.at("/remove/0").asText()).isEqualTo("investigation");
        Files.writeString(t.file("impl","Books"),"\n",StandardOpenOption.APPEND);
        request.remove("investigation");
        var refused=t.call(request);
        t.refused(refused,"evidence_unavailable");
        assertThat(refused.size()).isEqualTo(3);
        assertThat(refused.toString()).doesNotContain("Books","listAll","phase","remove","grant");
        t.index();
        var full=t.call(SITE);
        t.refused(full,"full_index_required");
        assertThat(full.path("next").asText()).containsIgnoringCase("full");
        assertThat(full.has("remove")).isFalse();
    }

    @Test void publicAdviceSeparatesAmbiguityFromOpenMiss() throws Exception {
        t.index();
        var names=new HashMap<String,Object>();
        names.put("name","listAll");
        names.put("path","impl/src/main/java/p/Names.java");
        names.put("line",2);
        var ambiguous=t.call(names);
        t.refused(ambiguous,"ambiguous_target");
        assertThat(ambiguous.path("next").asText()).contains("id");
        names.put("line",10);
        var missing=t.call(names);
        t.refused(missing,"target_not_found");
        assertThat(missing.path("next").asText()).contains("line");
        var unsupported=t.call(Map.of("id","java.method:p.Port#run()"));
        t.refused(unsupported,"target_not_found");
        assertThat(unsupported).isEqualTo(missing);
        var none=t.call(Map.of("id","java.method:p.Names#listAll()"));
        t.status(none,"no_candidates");
        assertThat(none.path("next").asText()).contains("callers");
        var absent=t.call(Map.of("route","/missing","verb","GET"));
        t.status(absent,"no_anchor");
        assertThat(absent.path("next").asText()).contains("template");
        for(var page:List.of(ambiguous,missing,none,absent)) {
            assertThat(page.has("remove")).isFalse();
            assertThat(page.path("next").asText()).hasSizeLessThanOrEqualTo(160);
        }
    }
}
