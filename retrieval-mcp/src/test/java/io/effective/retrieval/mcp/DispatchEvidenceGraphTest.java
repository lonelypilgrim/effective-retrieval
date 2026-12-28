package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.zip.*;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class DispatchEvidenceGraphTest {
    static final String FIRST="java.method:p.Zed#pay()";
    static final String SECOND="java.method:p.Alpha#pay()";
    static final String PATH="src/main/java/p/";
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final Map<String,Object> args=new HashMap<>();
    @TempDir Path root;

    void write(String type,String body) throws Exception {
        Files.writeString(root.resolve(PATH+type+".java"),"package p;\n"+body);
    }

    @BeforeEach void setup() throws Exception {
        t.temp=root;
        t.setup();
        write("Zed","interface Zed { void pay(); }");
        write("Alpha","interface Alpha {\n void pay();\n}");
        write("Api","class Api implements Zed, Alpha {\n @Override\n public void pay() {}\n}");
        write("Alt","class Alt implements Alpha {\n public void pay() {}\n}");
        write("Other","class Other implements Zed {\n @Override\n public void pay() {}\n}");
        write("Pay","""
                class PayController {
                    Zed first;
                    Alpha second;
                    Api impl;
                    void call() {
                        first.pay();
                        second.pay();
                        second.pay();
                        impl.pay();
                    }
                }
                """);
        Files.writeString(root.resolve(TEST),"package p; class PayTest { Alpha api; void check(){ api.pay(); } }");
    }

    void index() throws Exception {
        t.index();
        var page=t.request("id",TARGET,"verification","sites");
        assertThat(page.has("generation")).as(page.toString()).isTrue();
        args.putAll(Map.of("name","pay","id",TARGET,"generation",page.get("generation").textValue(),
                "serviceChange",true,"verification","sites","evidenceRole","both","maxBytes",32768));
    }

    JsonNode call() { return t.call(CALL,args); }

    JsonNode explain() {
        args.put("explainDispatch",true);
        var page=call();
        assertThat(page.path("explainDispatch").asBoolean()).as(page.toString()).isTrue();
        return page;
    }

    Path graph() {
        return root.resolve(".effective-retrieval/graph-snapshot.json");
    }

    JsonNode snapshot() throws Exception {
        try(var input=new GZIPInputStream(Files.newInputStream(graph()))) {
            return t.mapper.readTree(input);
        }
    }

    @Test void graphAndCheckedPositions() throws Exception {
        index();
        var legacy=call();
        t.status(legacy,"checked_sites");
        assertThat(legacy.findValuesAsText("callee")).containsExactly(TARGET,FIRST);
        assertThat(legacy.toString()).doesNotContain("explainDispatch","provenance","alternatives","skippedInterfaceCount");
        var graph=snapshot();
        var ids=new HashSet<String>();
        for(var edge:graph.get("links")) {
            if (!Set.of("implements","overrides").contains(edge.get("type").asText())) continue;
            assertThat(edge.get("confidence").asText()).isEqualTo("EXACT");
            String expected=edge.get("sourceId").asText()+":"+edge.get("type").asText()+":"+edge.get("targetId").asText();
            assertThat(edge.get("id").asText()).isEqualTo(expected);
            ids.add(expected);
        }
        assertThat(ids).contains(TARGET+":overrides:"+FIRST).doesNotContain(TARGET+":overrides:"+SECOND);
        var page=explain();
        t.status(page,"checked_sites");
        assertThat(page.path("dispatch").asText()).isEqualTo("unknown");
        assertThat(page.path("execution").asText()).isEqualTo("unknown");
        assertThat(page.path("coverage").asText()).isEqualTo("open");
        assertThat(page.path("roleCount").intValue()).as(page.toString()).isEqualTo(5);
        assertThat(page.path("truncated").booleanValue()).isFalse();
        for(String field:List.of("skippedInterfaceCount","skippedImplementationCount","unsupportedOverrideCount",
                "omittedCount","omittedContractCount","unresolvedCount"))
            assertThat(page.required(field).intValue()).as(field).isZero();
        var contracts=page.get("contracts");
        assertThat(contracts.size()).isEqualTo(2);
        var alpha=contracts.get(0);
        assertThat(alpha.get("id").asText()).isEqualTo(SECOND);
        assertThat(alpha.get("provenance").asText()).isEqualTo("direct_signature");
        assertThat(alpha.has("override")).isFalse();
        assertThat(alpha.get("implementsEdge").asText()).isEqualTo("java.class:p.Api:implements:java.interface:p.Alpha");
        assertThat(alpha.get("line").intValue()).isEqualTo(3);
        assertThat(alpha.get("path").asText()).isEqualTo(PATH+"Alpha.java");
        assertThat(alpha.get("signature").asText()).isEqualTo("pay()");
        var zed=contracts.get(1);
        assertThat(zed.get("provenance").asText()).isEqualTo("override");
        assertThat(zed.has("implementsEdge")).isFalse();
        for(var field:legacy.at("/contracts/0").properties())
            assertThat(zed.get(field.getKey())).isEqualTo(field.getValue());
        assertThat(zed.get("id").asText()).isEqualTo(FIRST);
        assertThat(ids).contains(zed.get("override").asText());
        assertThat(ids).containsAll(contracts.findValuesAsText("implementsEdge"));
        for(int i=0;i<2;i++) {
            String type=i==0?"Alt":"Other";
            var contract=contracts.get(i);
            String id="java.method:p."+type+"#pay()";
            assertThat(graph.get("artifacts").findValuesAsText("id")).contains(id);
            assertThat(contract.get("omittedAlternatives").asInt()).isZero();
            assertThat(contract.get("alternatives")).isEqualTo(t.mapper.valueToTree(List.of(Map.of(
                    "id",id,"line",i==0?3:4,"path",PATH+type+".java",
                    "implementsEdge","java.class:p."+type+":implements:java.interface:p."+(i==0?"Alpha":"Zed")))));
        }
        assertThat(page.findValuesAsText("callee")).containsExactly(TARGET,SECOND,SECOND,SECOND,FIRST);
        assertThat(page.path("sites").findValuesAsText("line")).containsExactly("10","1","8","9","7");
        assertThat(page.path("sites").findValuesAsText("column")).containsExactly("14","57","16","16","15");
        assertThat(call()).isEqualTo(page);
        args.put("testRoles",true);
        var roles=call();
        assertThat(roles.get("contracts")).isEqualTo(contracts);
        assertThat(roles.findValuesAsText("testRole")).containsExactly("fixture");
        assertThat(roles.findValuesAsText("testReason")).containsExactly("helper");
        args.remove("testRoles");
        args.remove("explainDispatch");
        assertThat(call()).isEqualTo(legacy);
        assertThat(snapshot()).isEqualTo(graph);
    }

    @Test void trueOnlyBatchOption() throws Exception {
        index();
        for(Object value:List.of(false,1,"true",List.of(),Map.of())) {
            args.put("explainDispatch",value);
            t.error(call(),"invalid_request");
        }
        args.put("explainDispatch",true);
        args.remove("serviceChange");
        t.error(call(),"invalid_request");
        t.error(t.request("explainDispatch",true),"invalid_request");
        args.put("serviceChange",true);
        args.put("known",List.of());
        t.error(call(),"invalid_request");
        args.remove("known");
        args.put("generation","stale");
        t.error(call(),"evidence_unavailable");
    }

    @Test void exactBytesAndSiteLimits() throws Exception {
        index();
        var all=explain();
        args.put("limit",1);
        var one=call();
        assertThat(one.at("/sites/0")).isEqualTo(all.at("/sites/0"));
        assertThat(one.path("omittedCount").asInt()).isEqualTo(4);
        assertThat(one.path("truncated").asBoolean()).isTrue();
        int size=one.toString().getBytes(UTF_8).length;
        args.remove("limit");
        args.put("maxBytes",size);
        assertThat(call()).isEqualTo(one);
        args.put("maxBytes",size-1);
        t.error(call(),"response_limit");
        args.put("maxBytes",1024);
        t.error(call(),"response_limit");
        args.put("maxBytes",all.toString().getBytes(UTF_8).length-1);
        var prefix=call();
        assertThat(prefix.get("sites").size()).isEqualTo(4);
        assertThat(prefix.path("omittedCount").asInt()).isOne();
        assertThat(prefix.path("contracts")).isEqualTo(all.get("contracts"));
        for(int i=0;i<4;i++) assertThat(prefix.get("sites").get(i)).isEqualTo(all.get("sites").get(i));
    }

    @Test void staleAlternativeAndPortRefuseWithoutPoisoningDefault() throws Exception {
        index();
        var original=call();
        var checked=explain();
        for(String file:List.of("Alt","Alpha","Other","Zed","Api","Pay")) {
            Path path=root.resolve(PATH+file+".java");
            String source=Files.readString(path);
            Files.writeString(path,source+"\n");
            t.error(call(),"evidence_unavailable");
            if (file.equals("Alt")) {
                args.remove("explainDispatch");
                assertThat(call()).isEqualTo(original);
                args.put("explainDispatch",true);
            }
            Files.writeString(path,source);
            assertThat(call()).isEqualTo(checked);
        }
    }

    @Test void publishedOverloadSurvivesButCannotSupportAlternatives() throws Exception {
        write("Zed","interface Zed { void pay(); void pay(int arg); }");
        write("Api","class Api implements Zed, Alpha { public void pay(){} public void pay(int arg){} }");
        index();
        var legacy=call();
        var page=explain();
        assertThat(page.get("contracts").size()).isOne();
        assertThat(page.at("/contracts/0/override")).isEqualTo(legacy.at("/contracts/0/override"));
        assertThat(page.at("/contracts/0/id").asText()).isEqualTo(FIRST);
        assertThat(page.at("/contracts/0/alternatives").size()).isZero();
        assertThat(page.get("skippedInterfaceCount").asInt()).isOne();
        assertThat(page.get("skippedImplementationCount").asInt()).isOne();
        assertThat(page.get("sites")).isEqualTo(legacy.get("sites"));
    }

    @Test void unsupportedDirectDeclarationsCountOnce() throws Exception {
        write("Abs","abstract class Abs implements Alpha { public void pay(){} }");
        write("Generic","class Generic<T> implements Alpha { public void pay(){} }");
        write("Missing","class Missing extends Alt implements Alpha {}");
        write("Over","class Over implements Alpha { public void pay(){} public void pay(int x){} }");
        write("Child","class Child extends Alt { public void pay(){} }");
        Files.writeString(root.resolve(TEST),"package p; class PayTest implements Alpha { public void pay(){} }");
        index();
        var page=explain();
        assertThat(page.get("skippedImplementationCount").asInt()).isEqualTo(5);
        assertThat(page.at("/contracts/0/alternatives").findValuesAsText("id")).containsExactly("java.method:p.Alt#pay()");
        assertThat(page.get("skippedInterfaceCount").asInt()).isZero();
        assertThat(page.get("truncated").asBoolean()).isFalse();
    }

    @Test void keepPublishedFirstEvenWhenItSortsLast() throws Exception {
        var names=new ArrayList<>(List.of("Zed","Alpha"));
        for(int i=0;i<7;i++) {
            names.add("I"+i);
            write("I"+i,"interface I"+i+" { void pay(); }");
        }
        write("Api","class Api implements "+String.join(",",names)+" { public void pay(){} }");
        index();
        var page=explain();
        assertThat(page.get("contracts").size()).isEqualTo(8);
        assertThat(page.at("/contracts/7/id").asText()).isEqualTo(FIRST);
        assertThat(page.at("/contracts/7/provenance").asText()).isEqualTo("override");
        assertThat(page.at("/contracts/6/id").asText()).isEqualTo("java.method:p.I5#pay()");
        assertThat(page.get("omittedContractCount").asInt()).isOne();
        assertThat(page.get("omittedCount").asInt()).isZero();
        assertThat(page.get("truncated").asBoolean()).isTrue();
    }

    @Test void alternativesSortedWithIndependentOmissionCount() throws Exception {
        for(int i=4;i>=0;i--) write("B"+i,"class B"+i+" implements Alpha { public void pay(){} }");
        index();
        var page=explain();
        var port=page.at("/contracts/0");
        assertThat(port.get("alternatives").findValuesAsText("id")).containsExactly(
                "java.method:p.Alt#pay()","java.method:p.B0#pay()","java.method:p.B1#pay()","java.method:p.B2#pay()");
        assertThat(port.get("omittedAlternatives").asInt()).isEqualTo(2);
        assertThat(page.at("/contracts/1/omittedAlternatives").asInt()).isZero();
        assertThat(page.get("skippedImplementationCount").asInt()).isZero();
        assertThat(page.get("truncated").asBoolean()).isFalse();
    }

    @Test void membershipOverflowIsNotAnEmptyPage() throws Exception {
        var names=new ArrayList<>(List.of("Zed","Alpha"));
        for(int i=0;i<63;i++) {
            names.add("I"+i);
            write("I"+i,"interface I"+i+" {}");
        }
        write("Api","class Api implements "+String.join(",",names)+" { public void pay(){} }");
        index();
        t.status(call(),"checked_sites");
        args.put("explainDispatch",true);
        t.error(call(),"evidence_unavailable");
    }

    @Test void incomingLimitSpansPorts() throws Exception {
        for(int i=0;i<125;i++) write("Other"+i,"abstract class Other"+i+" implements "+(i%2==0?"Zed":"Alpha")+" {}");
        index();
        args.put("explainDispatch",true);
        t.error(call(),"evidence_unavailable");
    }

    @Test void sameLineWithoutIndependentProofDoesNotGainSites() throws Exception {
        write("Pay","class PayController { Alpha api; void call(){ api.pay(); api.pay(); } }");
        index();
        args.put("evidenceRole","controller");
        var page=explain();
        assertThat(page.get("contracts").size()).isEqualTo(2);
        assertThat(page.get("sites").size()).isZero();
        assertThat(page.get("unresolvedCount").asInt()).isPositive();
        t.status(page,"no_sites");
    }

    @Test void schemaOffersOptionOnlyToServiceBatch() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_callers.schema.json")) {
            var schema=t.mapper.readTree(stream);
            var input=schema.get("inputSchema");
            assertThat(input.at("/properties/explainDispatch/enum").toString()).isEqualTo("[true]");
            assertThat(input.at("/properties/explainDispatch/type").asText()).isEqualTo("boolean");
            for(var branch:input.get("oneOf")) {
                assertThat(branch.get("properties").has("explainDispatch"))
                        .isEqualTo(branch.get("required").toString().contains("serviceChange"));
                assertThat(branch.get("required").toString()).doesNotContain("explainDispatch");
            }
            var output=schema.at("/outputSchema/properties");
            assertThat(output.at("/explainDispatch/enum").toString()).isEqualTo("[true]");
            for(String name:List.of("skippedInterfaceCount","skippedImplementationCount")) {
                assertThat(output.get(name).get("type").asText()).isEqualTo("integer");
                assertThat(output.get(name).get("minimum").asInt()).isZero();
            }
        }
    }

    @Test void exactlyEightContractsAndFourAlternativesFitWithoutOmissions() throws Exception {
        var names=new ArrayList<>(List.of("Zed","Alpha"));
        for(int i=0;i<62;i++) {
            names.add("P"+i);
            write("P"+i,"interface P"+i+" { "+(i<6?"void pay();":"")+" }");
        }
        write("Api","class Api implements "+String.join(",",names)+" { public void pay(){} }");
        for(int i=0;i<3;i++) write("Extra"+i,"class Extra"+i+" implements Alpha { public void pay(){} }");
        index();
        var page=explain();
        assertThat(page.get("contracts").size()).isEqualTo(8);
        assertThat(page.at("/contracts/7/id").asText()).isEqualTo(FIRST);
        assertThat(page.at("/contracts/0/alternatives").size()).isEqualTo(4);
        assertThat(page.get("contracts").findValuesAsText("omittedAlternatives")).containsOnly("0");
        assertThat(page.get("skippedInterfaceCount").asInt()).isEqualTo(56);
        assertThat(page.get("omittedContractCount").asInt()).isZero();
        assertThat(page.get("truncated").asBoolean()).isFalse();
        args.put("evidenceRole","test");
        args.put("maxBytes",1024);
        t.error(call(),"response_limit");
    }

    @Test void earlierIncompletePortDoesNotDisplacePublishedOverride() throws Exception {
        write("Aardvark","interface Aardvark { void pay(int n); }");
        write("Api","class Api implements Aardvark, Zed, Alpha { public void pay(){} }");
        index();
        var legacy=call();
        assertThat(legacy.at("/contracts/0/id").asText()).isEqualTo(FIRST);
        var page=explain();
        assertThat(page.at("/contracts/1/override")).isEqualTo(legacy.at("/contracts/0/override"));
        assertThat(page.at("/contracts/0/id").asText()).isEqualTo(SECOND);
        assertThat(page.get("skippedInterfaceCount").asInt()).isOne();
        assertThat(page.get("contracts").findValuesAsText("provenance")).containsExactly("direct_signature","override");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void importedMethodsBelongToTheResolvedTypeOnly(boolean collision) throws Exception {
        Path external=Files.createDirectories(root.resolve("src/main/java/q"));
        Files.writeString(external.resolve("Remote.java"),"package q; public interface Remote { void pay(); }");
        Files.writeString(external.resolve("Other.java"),"package q; public class Other implements Remote { public void pay(){} }");
        write("Api","import q.Remote; class Api implements Zed, Remote { public void pay(){} }");
        if (collision) write("Remote","interface Remote { void pay(); }");
        if (collision) write("Alt","class Alt implements Remote { public void pay(){} }");
        index();
        var page=explain();
        var links=snapshot().get("links").findValuesAsText("id");
        String edge="java.class:p.Api:implements:java.interface:q.Remote";
        if (collision) {
            assertThat(links).doesNotContain(edge,"java.class:p.Api:implements:java.interface:p.Remote");
            assertThat(page.get("contracts").size()).isOne();
            assertThat(page.at("/contracts/0/id").asText()).isEqualTo(FIRST);
            return;
        }
        assertThat(links).contains(edge);
        assertThat(page.get("contracts").size()).isEqualTo(2);
        assertThat(page.at("/contracts/1/id").asText()).isEqualTo("java.method:q.Remote#pay()");
        assertThat(page.at("/contracts/1/alternatives").findValuesAsText("id")).containsExactly("java.method:q.Other#pay()");
        assertThat(page.at("/contracts/1/implementsEdge").asText()).isEqualTo("java.class:p.Api:implements:java.interface:q.Remote");
        assertThat(page.findValuesAsText("callee")).containsExactly(TARGET,FIRST);
    }
}
