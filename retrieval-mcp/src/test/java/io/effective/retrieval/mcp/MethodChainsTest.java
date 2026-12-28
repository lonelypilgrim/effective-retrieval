package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentServicePathsTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class MethodChainsTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String SINGLE=WEB.replace("port.run();\n        port.run();","port.run();");
    static final List<Map<String,Object>> VIEWS=List.of(BASIC,FULL,COMPACT);
    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",SINGLE);
    }
    @Test void overloadedRoutesBindTheirOwnMethods() throws Exception {
        t.write("web","Web",SINGLE.replace("serve()","serve(String key)")
                .replace("    private Port", """
                    @GetMapping("/other")
                    public void serve(Long key) {}
                """+"    private Port"));
        t.index();
        for(var view:VIEWS) {
            var page=t.call(view);
            t.status(page,"candidates");
            assertThat(t.call(view)).isEqualTo(page);
            assertThat(page.at("/handler/name").asText()).isEqualTo("serve");
            assertThat(page.at("/handler/line").asInt()).isEqualTo(10);
            assertThat(page.at("/candidates/0/call/line").asInt()).isEqualTo(11);
            assertThat(page.get("methodChains").size()).isOne();
            var row=page.at("/methodChains/0");
            assertThat(row.path("handler").asText()).isEqualTo("serve");
            assertThat(row.path("service").asText()).isEqualTo("run");
            assertThat(row.path("operation").asText()).isEqualTo("fetch");
            assertThat(row.path("table").asText()).isEqualTo("LOGS");
            assertThat(row.path("serviceCall").asText()).isEqualTo("stored_call");
            assertThat(row.path("operationKind").asText()).isEqualTo("stored_call");
            assertThat(row.path("candidate").asInt(-1)).isZero();
            assertThat(row.path("path").asInt(-1)).isZero();
            assertThat(row.has("facade")).isFalse();
            assertThat(row.toString()).doesNotContain("First","Store","Port","proof");
            var other=new HashMap<>(view);
            other.put("route","/other");
            var empty=t.call(other);
            t.status(empty,"no_candidates");
            assertThat(empty.has("methodChains")).isFalse();
        }
        Files.writeString(t.file("web","Web")," ",StandardOpenOption.APPEND);
        t.refused(t.call(COMPACT),"evidence_unavailable");
        assertThat(t.call(BASIC).has("methodChains")).isFalse();
    }
    @Test void storedBeforeObservedWithStablePathReferences() throws Exception {
        t.write("impl","First",IMPL.replace("store.fetch();","store.count();\n        store.fetch();"));
        t.write("web","Web",WEB);
        t.index();
        for(var view:VIEWS) {
            var page=t.call(view);
            t.status(page,"candidates");
            assertThat(page.get("methodChains").size()).isEqualTo(4);
            for(int i=0;i<4;i++) {
                var row=page.at("/methodChains/"+i);
                int c=row.path("candidate").asInt(-1), p=row.path("path").asInt(-1);
                assertThat(c).isEqualTo(i%2);
                assertThat(p).isEqualTo(i<2?1:0);
                var path=page.at("/candidates/"+c+"/paths/"+p);
                assertThat(row.path("operation")).isEqualTo(path.at("/operation/name"));
                assertThat(row.path("operationKind")).isEqualTo(path.at("/operation/kind"));
                assertThat(row.path("operation").asText()).isEqualTo(i<2?"fetch":"count");
                assertThat(row.path("operationKind").asText()).isEqualTo(i<2?"stored_call":"source_observation");
                assertThat(path.path("dispatch").asText()).isEqualTo("unknown");
            }
        }
    }
    @Test void distinctDelegateAndSecondaryTable() throws Exception {
        t.write("api","Clock","public interface Clock { void tick(); }");
        t.write("worker","ClockImpl","""
            public class ClockImpl implements Clock {
                private Events events;
                @Override public void tick() {
                    events.record();
                }
            }
            """);
        t.write("data","Event",DATA.replace("Item","Event").replace("logs","events"));
        t.write("data","Events",STORE.replace("Store","Events").replace("Item","Event").replace("fetch","record"));
        t.index();
        var joined=t.call(INVESTIGATE);
        t.status(joined,"candidates");
        var first=joined.at("/candidates/0");
        assertThat(first.at("/implementation/name").textValue()).isEqualTo("run");
        assertThat(first.at("/paths/0/answer/table").textValue()).isEqualTo("logs");
        var joinedPath=first.at("/paths/1");
        assertThat(joinedPath.at("/answer/service").textValue()).isEqualTo("tick");
        assertThat(joinedPath.at("/answer/operation").textValue()).isEqualTo("record");
        assertThat(joinedPath.at("/answer/table").textValue()).isEqualTo("events");
        assertThat(joinedPath.at("/via/implementation/name").textValue()).isEqualTo("tick");
        assertThat(joinedPath.at("/via/call/line").intValue()).isEqualTo(10);
        assertThat(joinedPath.at("/ref/path").intValue()).isEqualTo(1);
        assertThat(joined.path("observedPaths").intValue()).isEqualTo(2);
        for(var view:VIEWS) {
            var page=t.call(view);
            t.status(page,"candidates");
            assertThat(page.get("methodChains").size()).isEqualTo(2);
            assertThat(page.at("/methodChains/0/service").asText()).isEqualTo("run");
            assertThat(page.at("/methodChains/0/operation").asText()).isEqualTo("fetch");
            assertThat(page.at("/methodChains/0/table").asText()).isEqualTo("LOGS");
            var via=page.at("/methodChains/1");
            assertThat(via.path("service").asText()).isEqualTo("tick");
            assertThat(via.path("facade").asText()).isEqualTo("run");
            assertThat(via.path("operation").asText()).isEqualTo("record");
            assertThat(via.path("table").asText()).isEqualTo("EVENTS");
            assertThat(via.path("path").asInt(-1)).isOne();
            assertThat(page.at("/candidates/0/paths/1/via/implementation/name")).isEqualTo(via.get("service"));
        }
    }
    @Test void noMappingNoSummary() throws Exception {
        t.write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        t.index();
        for(var view:VIEWS) {
            var page=t.call(view);
            t.status(page,"candidates");
            assertThat(page.has("methodChains")).isFalse();
        }
    }
}
