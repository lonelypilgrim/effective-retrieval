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
class ConcretePathsTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String SINGLE=DelegatedPathsTest.SINGLE.replace("Port port","Direct port");
    static final String DIRECT="""
        import org.springframework.stereotype.Service;
        @Service("do-not-copy")
        public class Direct {
            private Store store;
            public void run() {
                store.fetch();
            }
        }
        """;
    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",SINGLE);
        t.write("impl","Direct",DIRECT);
    }
    private void at(JsonNode node,String path,int line) {
        assertThat(node.path("path").asText()).isEqualTo(path);
        assertThat(node.path("line").asInt()).isEqualTo(line);
    }
    @Test void completeChain() throws Exception {
        t.index();
        for(var args:List.of(FULL,BASIC,COMPACT)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(t.call(args)).isEqualTo(page);
            assertThat(page.get("limits").size()).isZero();
            assertThat(page.get("candidates").size()).isOne();
            assertThat(page.at("/handler/name").asText()).isEqualTo("serve");
            at(page.get("handler"),"web/src/main/java/p/Web.java",8);
            var branch=page.at("/candidates/0");
            if (args==COMPACT) {
                assertThat(branch.fieldNames()).toIterable().containsExactly(
                        "call","dispatch","implementation","paths","service","direct");
                assertThat(branch.at("/paths/0").fieldNames()).toIterable().containsExactly(
                        "dispatch","entity","execution","operation","repository","table");
                assertThat(branch.path("paths").isArray()).isTrue();
            }
            assertThat(branch.has("override")).isFalse();
            assertThat(branch.get("service")).isEqualTo(branch.get("implementation"));
            assertThat(branch.at("/service/name").asText()).isEqualTo("run");
            assertThat(branch.at("/dispatch").asText()).isEqualTo("unknown");
            at(branch.get("service"),"impl/src/main/java/p/Direct.java",6);
            at(branch.get("direct"),"impl/src/main/java/p/Direct.java",3);
            assertThat(branch.at("/direct/name").asText()).isEqualTo("org.springframework.stereotype.Service");
            at(branch.get("call"),"web/src/main/java/p/Web.java",9);
            assertThat(branch.at("/call/column").asInt()).isEqualTo(14);
            assertThat(branch.at("/call/confidence").asText()).isIn("EXACT","INFERRED");
            if(args!=COMPACT) {
                assertThat(branch.at("/call/proof").asText()).isNotBlank();
                assertThat(branch.at("/call/callee").asText()).isEqualTo("java.method:p.Direct#run()");
                assertThat(branch.at("/call/caller").asText()).isEqualTo("java.method:p.Web#serve()");
                assertThat(branch.at("/service/id").asText()).isEqualTo("java.method:p.Direct#run()");
            } else {
                assertThat(t.mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(6144);
                assertThat(branch.get("call").has("proof")).isFalse();
            }
            assertThat(branch.get("paths").size()).isOne();
            var path=branch.at("/paths/0");
            at(path.get("operation"),"impl/src/main/java/p/Direct.java",7);
            at(path.get("repository"),"data/src/main/java/p/Store.java",3);
            at(path.get("entity"),"data/src/main/java/p/Item.java",6);
            at(path.get("table"),"data/src/main/java/p/Item.java",5);
            assertThat(path.at("/operation/name").asText()).isEqualTo("fetch");
            assertThat(path.at("/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(path.at("/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
            assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
            assertThat(path.at("/execution").asText()).isEqualTo("unknown");
            assertThat(path.at("/dispatch").asText()).isEqualTo("unknown");
            assertThat(path.has("via")).isFalse();
            assertThat(page.at("/methodChains/0/service").asText()).isEqualTo("run");
            assertThat(page.at("/methodChains/0/operation").asText()).isEqualTo("fetch");
            assertThat(page.at("/methodChains/0/candidate").asInt(-1)).isZero();
            assertThat(page.at("/methodChains/0/path").asInt(-1)).isZero();
        }
        t.write("impl","Direct",DIRECT.replace("store.fetch();",""));
        t.refused(t.call(COMPACT),"evidence_unavailable");
    }
    private void noBranch() throws Exception {
        t.index();
        for(var args:List.of(FULL,COMPACT)) {
            var page=t.call(args);
            t.status(page,"no_candidates");
            assertThat(page.get("candidates").size()).isZero();
            assertThat(page.has("methodChains")).isFalse();
        }
    }
    @Test void plainHelperIsInsufficient() throws Exception {
        t.write("impl","Direct",DIRECT.replace("@Service(\"do-not-copy\")",""));
        noBranch();
    }
    @Test void unrelatedAnnotationIsInsufficient() throws Exception {
        t.write("impl","Direct",DIRECT.replace("org.springframework.stereotype.Service","other.Service"));
        noBranch();
    }
    @Test void rejectOverloadedName() throws Exception {
        t.write("impl","Direct",DIRECT.replace("private Store","public void run(int n) {}\n    private Store"));
        noBranch();
    }
    @Test void ambiguousReceiverImport() throws Exception {
        t.write("web","Web","import unrelated.Direct;\nimport p.Direct;\n"+SINGLE);
        noBranch();
    }
    @Test void shadowedParameter() throws Exception {
        t.write("web","Web",SINGLE.replace("serve()","serve(Direct port)"));
        noBranch();
    }
    @Test void localVariable() throws Exception {
        t.write("web","Web",SINGLE.replace("port.run();","Direct port = this.port;\n        port.run();"));
        noBranch();
    }
    @Test void staticMethod() throws Exception {
        t.write("impl","Direct",DIRECT.replace("public void","public static void").replace("private Store","private static Store"));
        noBranch();
    }
    @Test void lambdaIsNotADirectHandlerCall() throws Exception {
        t.write("web","Web",SINGLE.replace("port.run();","Runnable job = () -> port.run();"));
        noBranch();
    }
    @Test void noInferenceFromSubclass() throws Exception {
        t.write("impl","Child","public class Child extends Direct {}");
        t.write("web","Web",SINGLE.replace("Direct port","Child port"));
        noBranch();
    }
    @Test void missingTableKeepsServiceOnly() throws Exception {
        t.write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        t.index();
        var page=t.call(FULL);
        t.status(page,"candidates");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.at("/candidates/0/stops/0/reason").asText()).isEqualTo("missing_mapping");
        assertThat(page.get("limits").toString()).contains("missing_persistence_witness");
        assertThat(page.has("methodChains")).isFalse();
    }
    @Test void oversizedUseList() throws Exception {
        t.write("web","Web",SINGLE.replace("port.run();","port.run();\n".repeat(129)));
        t.index();
        var page=t.call(FULL);
        t.status(page,"no_candidates");
        assertThat(page.get("limits").toString()).contains("concrete_uses");
    }
    private void fanout(int n,boolean mixed) throws Exception {
        var fields=new StringBuilder();
        var calls=new StringBuilder();
        for(int i=0;i<n;i++) {
            t.write("impl","Concrete"+i,DIRECT.replace("Direct","Concrete"+i).replace("do-not-copy","bean"+i));
            fields.append("private Concrete"+i+" ref"+i+";\n");
            calls.append("ref"+i+".run();\n");
        }
        var web=mixed?DelegatedPathsTest.SINGLE:SINGLE;
        t.write("web","Web",web.replace("@GetMapping",fields+"@GetMapping")
                .replace("port.run();",(mixed?"port.run();\n":"")+calls));
        t.index();
    }
    @Test void ninthTargetMarksPartialCoverage() throws Exception {
        fanout(9,false);
        var page=t.call(COMPACT);
        t.status(page,"candidates");
        assertThat(page.get("limits").toString()).isEqualTo("[\"concrete_targets\"]");
        assertThat(page.get("candidates").size()).isEqualTo(8);
        assertThat(t.call(COMPACT)).isEqualTo(page);
        for(int i=0;i<8;i++) {
            var branch=page.at("/candidates/"+i);
            assertThat(branch.at("/service/path").asText()).isEqualTo("impl/src/main/java/p/Concrete"+i+".java");
            assertThat(branch.at("/call/line").asInt()).isEqualTo(18+i);
        }
    }
    @Test void eightTargetsAreNotClipped() throws Exception {
        fanout(8,false);
        var page=t.call(COMPACT);
        t.status(page,"candidates");
        assertThat(page.get("limits").size()).isZero();
        assertThat(page.get("candidates").size()).isEqualTo(8);
    }
    @Test void mixedLegacyDelegation() throws Exception {
        t.write("impl","First",DelegatedPathsTest.FACADE);
        t.write("api","Task","public interface Task {\n    void execute();\n}");
        t.write("worker","Worker",DelegatedPathsTest.SERVICE);
        fanout(9,true);
        for(var args:List.of(COMPACT,FULL)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.get("candidates").size()).isOne();
            assertThat(page.get("limits").toString()).isEqualTo("[\"missing_mapping\"]");
            var branch=page.at("/candidates/0");
            assertThat(branch.has("direct")).isFalse();
            assertThat(branch.at("/call/line").asInt()).isEqualTo(18);
            assertThat(branch.at("/service/path").asText()).endsWith("/Port.java");
            assertThat(branch.get("paths").size()).isEqualTo(2);
            assertThat(branch.at("/paths/0/operation/line").asInt()).isEqualTo(9);
            assertThat(branch.at("/paths/1/via/call/line").asInt()).isEqualTo(10);
            assertThat(branch.at("/paths/1/operation/path").asText()).endsWith("/Worker.java");
        }
    }

    private String wildcard() {
        return "import p.Direct;\nimport org.springframework.web.bind.annotation.*;\n"
                +SINGLE.replace("serve()","serve(@RequestParam Integer page)");
    }
    @Test void unrelatedParametersDoNotInvalidateFieldEvidence() throws Exception {
        t.write("web","Web",wildcard());
        t.index();
        var page=t.call(COMPACT);
        t.status(page,"candidates");
        at(page.get("handler"),"web/src/main/java/p/Web.java",10);
        at(page.at("/candidates/0/call"),"web/src/main/java/p/Web.java",11);
        assertThat(page.at("/candidates/0/paths/0/operation/name").asText()).isEqualTo("fetch");
    }
    @Test void wildcardDoesNotGrantReceiver() throws Exception {
        t.write("web","Web",wildcard().replace("import p.Direct;",""));
        noBranch();
    }
    @Test void wildcardWithShadow() throws Exception {
        t.write("web","Web",wildcard().replace("Integer page","Integer page, Direct port"));
        noBranch();
    }
    @Test void noBorrowingCallFromSibling() throws Exception {
        t.write("web","Web",wildcard().replace("port.run();","}\n public void sibling() { port.run();"));
        noBranch();
    }
    @Test void absentPluginsCannotInferFacts() {
        io.effective.retrieval.core.api.plugin.ServiceSyntax unsupported=(a,s,p)->Optional.empty();
        assertThat(unsupported.receiverUses(null,"",x->true)).isEmpty();
        io.effective.retrieval.core.api.plugin.ServiceSyntax.Tables legacy=(a,s,id)->Optional.of(
                new io.effective.retrieval.core.api.plugin.ServiceSyntax.Tables.Location(5,2));
        String multiline="@Table(\n name =\n \"logs\")";
        assertThat(legacy.explicitTable(null,multiline,"id",x->true).orElseThrow().tableLine()).isEqualTo(2);
        assertThat(legacy.explicitTableLiteral(null,multiline,"id",x->true)).isEmpty();
    }
    @Test void literalOnAnotherLine() throws Exception {
        t.write("data","Item",DATA.replace("name = \"logs\"","\n name =\n \"logs\""));
        t.index();
        for(var args:List.of(COMPACT,FULL)) {
            var page=t.call(args);
            t.status(page,"candidates");
            var table=page.at("/candidates/0/paths/0/table");
            at(table,"data/src/main/java/p/Item.java",7);
            assertThat(table.path("mappingLine").asInt()).isEqualTo(4);
            assertThat(table.path("id").asText()).endsWith(";table=u:LOGS");
        }
    }
    @Test void preserveSeparateRepositoryObservations() throws Exception {
        t.write("impl","Direct",DIRECT.replace("store.fetch();","store.findAll();\n        store.count();"));
        t.index();
        for(var args:List.of(COMPACT,FULL)) {
            var page=t.call(args);
            t.status(page,"candidates");
            var paths=page.at("/candidates/0/paths");
            assertThat(paths.size()).isEqualTo(2);
            assertThat(paths.at("/0/operation/name").asText()).isEqualTo("findAll");
            assertThat(paths.at("/1/operation/name").asText()).isEqualTo("count");
            assertThat(page.path("limits").size()).isZero();
            int line=7;
            for(var path:paths) {
                var op=path.get("operation");
                at(op,"impl/src/main/java/p/Direct.java",line++);
                assertThat(op.get("kind").asText()).isEqualTo("source_observation");
                assertThat(op.get("methodResolution").asText()).isEqualTo("unresolved");
                assertThat(op.get("hint").asText()).isEqualTo("HEURISTIC");
                assertThat(op.has("proof")).isFalse();
                assertThat(op.has("target")).isFalse();
                assertThat(path.path("execution").asText()).isEqualTo("unknown");
                assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
            }
        }
    }
    private void rejectGroup(String operations) throws Exception {
        t.write("impl","Direct",DIRECT.replace("private Store","private Clock clock;\n    private Store")
                .replace("store.fetch();",operations+"\n        clock.tick();"));
        t.index();
        var page=t.call(FULL);
        t.status(page,"candidates");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.get("limits").toString()).contains("unverified_operation","missing_persistence_witness");
        var stops=page.at("/candidates/0/stops");
        assertThat(stops.get(stops.size()-1).get("name").asText()).isEqualTo("tick");
        assertThat(page.has("methodChains")).isFalse();
    }
    @Test void ambiguousLineSuppressesEntireHint() throws Exception {
        rejectGroup("store.findAll(); store.count();\n        store.deleteAll();");
    }
    @Test void competingStoredCallCannotRescueAnotherHint() throws Exception {
        rejectGroup("store.findAll(); store.fetch();\n        store.count();");
    }
    @Test void cappedInterfaceWalkDoesNotFallThrough() throws Exception {
        StringBuilder api=new StringBuilder("public interface Port {\n");
        StringBuilder calls=new StringBuilder();
        for(int i=0;i<9;i++) {
            api.append("void missing"+i+"();\n");
            calls.append("api.missing"+i+"();\n");
        }
        t.write("api","Port",api+"}");
        t.write("web","Web",SINGLE.replace("private Direct","private Port api;\n    private Direct")
                .replace("port.run();",calls+"port.run();"));
        t.index();
        var page=t.call(COMPACT);
        t.status(page,"no_candidates");
        assertThat(page.get("limits").toString()).contains("interface_targets");
        assertThat(page.get("candidates").size()).isZero();
    }
    private static final String RECORD=SINGLE.replace("class Web {","class Web { record Input(int value) {}");

    @Test void unrelatedMemberRecordKeepsDirectProof() throws Exception {
        t.write("web","Web",RECORD);
        completeChain();
    }

    @Test void explicitThisRemainsBoundToTheField() throws Exception {
        t.write("web","Web",RECORD.replace("port.run();","this.port.run();"));
        t.index();
        var result=t.call(COMPACT);
        t.status(result,"candidates");
        assertThat(result.at("/candidates/0/call/column").asInt()).isEqualTo(19);
        assertThat(result.at("/candidates/0/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
    }

    @Test void inheritedClassMemberCouldHideService() throws Exception {
        t.write("web","Web",RECORD.replace("class Web {","class Web extends Parent {"));
        noBranch();
    }

    @Test void inheritedInterfaceMemberCouldHideService() throws Exception {
        t.write("web","Web",RECORD.replace("class Web {","class Web implements Contract {"));
        noBranch();
    }

    @Test void competingRecordIsNotAServiceFieldType() throws Exception {
        t.write("web","Web",RECORD.replace("record Input","record Direct"));
        noBranch();
    }

    @Test void otherMemberTypesRemainUnsupported() throws Exception {
        t.write("web","Web",RECORD.replace("record Input(int value)","class Input"));
        noBranch();
    }

    @Test void memberRecordDoesNotUnshadowField() throws Exception {
        t.write("web","Web",RECORD.replace("serve()","serve(Direct port)"));
        noBranch();
    }
}
