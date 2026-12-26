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
class DelegatedPathsTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String SINGLE=WEB.replace("port.run();\n        port.run();","port.run();");
    static final String FACADE=IMPL.replace("Clock clock","Task task").replace("clock.tick()","task.execute()");
    static final String SERVICE="""
        public class Worker implements Task {
            private Store store;
            @Override
            public void execute() {
                store.fetch();
            }
        }
        """;
    static final List<Map<String,Object>> VIEWS=List.of(BASIC,COMPACT,FULL);
    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",SINGLE);
        t.write("impl","First",FACADE);
        t.write("api","Task","public interface Task {\n    void execute();\n}");
        t.write("worker","Worker",SERVICE);
    }
    JsonNode paths(Map<String,Object> args) throws Exception {
        var page=t.call(args);
        t.status(page,"candidates");
        assertThat(t.call(args)).isEqualTo(page);
        assertThat(page.path("candidates").size()).isOne();
        var top=page.at("/candidates/0");
        assertThat(top.at("/implementation/name").asText()).isEqualTo("run");
        assertThat(top.at("/implementation/path").asText()).endsWith("/First.java");
        assertThat(top.at("/call/line").asInt()).isEqualTo(9);
        assertThat(top.at("/call/path").asText()).endsWith("/Web.java");
        assertThat(top.at("/dispatch").asText()).isEqualTo("unknown");
        return top.get("paths");
    }
    void direct(JsonNode path) {
        assertThat(path.has("via")).isFalse();
        assertThat(path.at("/operation/path").asText()).endsWith("/First.java");
        assertThat(path.at("/operation/line").asInt()).isEqualTo(9);
        assertThat(path.at("/operation/name").asText()).isEqualTo("fetch");
        assertThat(path.at("/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
        assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
        assertThat(path.at("/table/line").asInt()).isEqualTo(5);
    }
    @Test void directAndDelegated() throws Exception {
        t.index();
        for(var args:VIEWS) {
            var rows=paths(args);
            assertThat(rows.size()).isEqualTo(2);
            direct(rows.get(0));
            var path=rows.get(1);
            var via=path.path("via");
            if (Boolean.TRUE.equals(args.get("compact"))) {
                assertThat(path.fieldNames()).toIterable().containsExactly(
                        "dispatch","entity","execution","operation","repository","table","via");
            } else {
                assertThat(path.fieldNames()).toIterable().containsExactly(
                        "dispatch","entity","execution","field","operation","repository","table","via");
            }
            assertThat(via.at("/call/path").asText()).endsWith("/First.java");
            assertThat(via.at("/call/line").asInt()).isEqualTo(10);
            assertThat(via.at("/call/column").asInt()).isEqualTo(14);
            assertThat(via.at("/call/kind").asText()).isEqualTo("stored_call");
            assertThat(via.at("/call/methodResolution").asText()).isEqualTo("must");
            assertThat(via.at("/service/path").asText()).endsWith("/Task.java");
            assertThat(via.at("/service/line").asInt()).isEqualTo(3);
            assertThat(via.at("/service/name").asText()).isEqualTo("execute");
            assertThat(via.at("/implementation/path").asText()).endsWith("/Worker.java");
            assertThat(via.at("/implementation/line").asInt()).isEqualTo(5);
            assertThat(via.at("/implementation/name").asText()).isEqualTo("execute");
            assertThat(via.path("dispatch").asText()).isEqualTo("unknown");
            assertThat(path.path("execution").asText()).isEqualTo("unknown");
            assertThat(path.at("/operation/path").asText()).endsWith("/Worker.java");
            assertThat(path.at("/operation/name").asText()).isEqualTo("fetch");
            assertThat(path.at("/operation/line").asInt()).isEqualTo(6);
            assertThat(path.at("/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(path.at("/repository/path").asText()).endsWith("/Store.java");
            assertThat(path.at("/entity/path").asText()).endsWith("/Item.java");
            assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
            if(args==COMPACT) {
                assertThat(via.has("override")).isFalse();
                assertThat(via.at("/call").has("proof")).isFalse();
            } else {
                assertThat(via.at("/override/proof").asText()).isNotBlank();
                assertThat(via.at("/override/confidence").asText()).isEqualTo("EXACT");
                assertThat(via.at("/override/source").asText()).isEqualTo("java.method:p.Worker#execute()");
                assertThat(via.at("/override/target").asText()).isEqualTo("java.method:p.Task#execute()");
                assertThat(via.at("/call/target").asText()).isEqualTo("java.method:p.Task#execute()");
                assertThat(via.at("/call/caller").asText()).isEqualTo("java.method:p.First#run()");
                assertThat(via.at("/call/proof").asText()).isNotBlank();
            }
        }
        var full=t.call(FULL);
        assertThat(full.at("/candidates/0/stops/0/name").asText()).isEqualTo("execute");
        assertThat(full.at("/candidates/0/paths/1/via/implementation/modulePath").asText()).isEqualTo("worker");
        assertThat(full.at("/candidates/0/paths/1/operation/declaration/name").asText()).isEqualTo("fetch");
    }
    @Test void observedTerminal() throws Exception {
        t.write("impl","First",FACADE.replace("store.fetch();",""));
        t.write("worker","Worker",SERVICE.replace("store.fetch()","store.findAll()"));
        t.index();
        for(var args:VIEWS) {
            var rows=paths(args);
            assertThat(rows.size()).isOne();
            assertThat(rows.at("/0/via/call/kind").asText()).isEqualTo("stored_call");
            assertThat(rows.at("/0/operation/kind").asText()).isEqualTo("source_observation");
            assertThat(rows.at("/0/operation/name").asText()).isEqualTo("findAll");
            assertThat(rows.at("/0/operation/methodResolution").asText()).isEqualTo("unresolved");
            assertThat(rows.at("/0/operation").has("proof")).isFalse();
            assertThat(rows.at("/0/operation").has("target")).isFalse();
            assertThat(rows.at("/0/table/line").asInt()).isEqualTo(5);
        }
    }
    @Test void independentAlternatives() throws Exception {
        t.write("worker","Other",SERVICE.replace("Worker","Other"));
        t.write("impl","First",FACADE.replace("task.execute();","task.execute();\n        task.execute();"));
        t.index();
        for(var args:VIEWS) {
            var rows=paths(args);
            assertThat(rows.size()).isEqualTo(5);
            direct(rows.get(0));
            var sites=new ArrayList<String>();
            for(int i=1;i<5;i++) {
                var via=rows.get(i).path("via");
                var site=via.at("/call/line").asInt();
                var impl=Path.of(via.at("/implementation/path").asText()).getFileName();
                sites.add(site+" "+impl);
                assertThat(via.path("dispatch").asText()).isEqualTo("unknown");
                assertThat(rows.get(i).at("/operation/path").asText()).endsWith("/"+impl);
            }
            assertThat(sites).containsExactlyInAnyOrder("10 Worker.java","11 Worker.java","10 Other.java","11 Other.java");
        }
    }
    private void directOnly() throws Exception {
        t.index();
        for(var args:VIEWS) {
            var rows=paths(args);
            assertThat(rows.size()).isOne();
            direct(rows.get(0));
            assertThat(rows.toString()).doesNotContain("Worker.java","via");
        }
    }
    @Test void localShadow() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","Task task=null; task.execute();"));
        directOnly();
    }
    @Test void unsupportedReceiver() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","((Task) task).execute();"));
        directOnly();
    }
    @Test void sameLineCalls() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","task.execute(); task.execute();"));
        directOnly();
    }
    @Test void unsupportedOverload() throws Exception {
        t.write("api","Task","public interface Task { void execute(String s); void execute(Long n); }");
        t.write("impl","First",FACADE.replace("task.execute()","task.execute(null)"));
        directOnly();
    }
    @Test void missingImplementation() throws Exception {
        Files.delete(t.file("worker","Worker"));
        directOnly();
    }
    @Test void missingMapping() throws Exception {
        t.write("worker","Worker",SERVICE.replace("Store store","Other store"));
        t.write("api","Other","public interface Other { void fetch(); }");
        directOnly();
    }
    @Test void selfDelegation() throws Exception {
        t.write("impl","First",FACADE.replace("Task task","Port task").replace("task.execute()","task.run()"));
        directOnly();
    }
    @Test void noThirdService() throws Exception {
        t.write("worker","Worker",SERVICE.replace("Store store","Next next").replace("store.fetch()","next.execute()"));
        t.write("api","Next","public interface Next {void execute();}");
        t.write("worker","Last",SERVICE.replace("Worker","Last").replace("Task","Next"));
        directOnly();
    }
    @Test void staleWorker() throws Exception {
        t.index();
        Files.writeString(t.file("worker","Worker")," ",StandardOpenOption.APPEND);
        for(var args:VIEWS) t.refused(t.call(args),"evidence_unavailable");
    }
    @Test void nineAndCapped() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","task.execute();\n".repeat(9)));
        t.index();
        var rows=paths(COMPACT);
        assertThat(rows.size()).isEqualTo(10);
        direct(rows.get(0));
        for(int i=1;i<10;i++) {
            assertThat(rows.get(i).at("/via/call/line").asInt()).isEqualTo(9+i);
            assertThat(rows.get(i).at("/operation/line").asInt()).isEqualTo(6);
        }
    }
    @Test void limitsPreserveDirect() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","task.execute();\n".repeat(20)));
        t.index();
        var rows=paths(COMPACT);
        direct(rows.get(0));
        assertThat(rows.size()).isEqualTo(16);
        var compact=t.call(COMPACT);
        assertThat(compact.path("limits").toString()).contains("paths","delegation_sites");
        var detail=t.call(FULL);
        t.status(detail,"candidates");
        direct(detail.at("/candidates/0/paths/0"));
        assertThat(detail.at("/candidates/0/paths").size()).isBetween(1,15);
        assertThat(detail.path("limits").toString()).contains("bytes");
    }
    @Test void overrideBudget() throws Exception {
        for(int j=0;j<33;j++) {
            String name="Work"+j;
            t.write("worker",name,SERVICE.replace("Worker",name).replace("store.fetch();",""));
        }
        t.index();
        var compact=t.call(COMPACT);
        t.status(compact,"candidates");
        assertThat(compact.path("limits").toString()).contains("delegation_overrides");
        direct(compact.at("/candidates/0/paths/0"));
    }
    @Test void returnToSameImplementationIsNotAnAlternative() throws Exception {
        Files.delete(t.file("worker","Worker"));
        var source=FACADE.replace("implements Port","implements Port,Task");
        int end=source.lastIndexOf('}');
        t.write("impl","First",source.substring(0,end)+" @Override public void execute(){ store.fetch(); }\n}");
        directOnly();
    }
    @Test void repetitionDoesNotStarveAnotherDirectBranch() throws Exception {
        t.write("web","Web",WEB);
        t.write("impl","First",FACADE.replace("task.execute();","task.execute();\n".repeat(10)));
        t.index();
        for(var args:VIEWS) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.path("candidates").size()).isEqualTo(2);
            var first=page.at("/candidates/0");
            var second=page.at("/candidates/1");
            assertThat(first.at("/call/line").asInt()).isEqualTo(9);
            assertThat(second.at("/call/line").asInt()).isEqualTo(10);
            direct(first.at("/paths/0"));
            direct(second.at("/paths/0"));
            int count=first.get("paths").size()+second.get("paths").size();
            assertThat(count).isBetween(2,16);
            if(args==COMPACT) assertThat(count).isEqualTo(16);
            assertThat(page.get("limits").toString()).contains("delegation_sites","paths");
        }
    }
    @Test void oversizedWorkerPreservesDirect() throws Exception {
        t.write("worker","Worker",SERVICE.replace("store.fetch();","store.fetch();\n".repeat(129)));
        t.index();
        for(var args:VIEWS) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.get("limits").toString()).contains("delegation_uses");
            assertThat(page.at("/candidates/0/paths").size()).isOne();
            direct(page.at("/candidates/0/paths/0"));
        }
    }
    @Test void sharedCapWithinOneWorker() throws Exception {
        t.write("impl","First",FACADE.replace("store.fetch();","store.fetch();\n".repeat(15)));
        t.write("worker","Worker",SERVICE.replace("store.fetch();","store.fetch();\n        store.fetch();"));
        t.index();
        var compact=t.call(COMPACT);
        t.status(compact,"candidates");
        var rows=compact.at("/candidates/0/paths");
        assertThat(rows.size()).isEqualTo(16);
        assertThat(compact.path("limits").toString()).contains("paths");
        for(int i=0;i<15;i++) {
            assertThat(rows.get(i).has("via")).isFalse();
            assertThat(rows.get(i).at("/operation/line").asInt()).isEqualTo(i+9);
        }
        assertThat(rows.at("/15/via/implementation/name").asText()).isEqualTo("execute");
        assertThat(rows.at("/15/operation/line").asInt()).isEqualTo(6);
    }
    @Test void strictMetadataSurvivesShedding() throws Exception {
        t.write("impl","First",FACADE.replace("task.execute();","task.execute();\n".repeat(15)));
        t.index();
        var args=new HashMap<>(FULL);
        args.put("verification","strict");
        var page=t.call(args);
        t.status(page,"candidates");
        assertThat(t.mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(32768);
        assertThat(page.path("verification").asText()).isEqualTo("strict");
        assertThat(page.path("limits").toString()).contains("bytes");
        var rows=page.at("/candidates/0/paths");
        assertThat(rows.size()).isBetween(2,15);
        direct(rows.get(0));
        assertThat(rows.at("/1/via/override/proof").asText()).isNotBlank();
        assertThat(rows.at("/1/via/call/proof").asText()).isNotBlank();
    }
}
