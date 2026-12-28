package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class AgentServicePathsTest {
    static final String TOOL="trace_service_candidates";
    @TempDir Path temp;
    Path root;
    McpToolGateway gateway;
    ObjectMapper mapper=new ObjectMapper();
    static final String WEB="""
        import org.springframework.web.bind.annotation.RestController;
        import org.springframework.web.bind.annotation.GetMapping;
        @RestController
        public class Web {
            private Port port;
            @GetMapping("/flow")
            public void serve() {
                port.run();
                port.run();
            }
        }
        """;
    static final String IMPL="""
        import org.springframework.context.annotation.Profile;
        @Profile("do-not-copy")
        public class First implements Port {
            private Store store;
            private Clock clock;
            @Override
            public void run(){
                store.fetch();
                clock.tick();
            }
        }
        """;
    static final String DATA="""
        import jakarta.persistence.Entity;
        import jakarta.persistence.Table;
        @Entity
        @Table(name = "logs")
        public class Item {}
        """;
    static final String STORE="""
        import org.springframework.data.jpa.repository.JpaRepository;
        public interface Store extends JpaRepository<Item, Long> {
            void fetch();
        }
        """;
    static final Map<String,Object> BASIC=Map.of("route","/flow","verb","GET");
    static final Map<String,Object> FULL=Map.of("route","/flow","verb","GET","evidencePaths",true);
    Path file(String module,String name) {return root.resolve(module+"/src/main/java/p/"+name+".java");}
    void write(String module,String name,String code) throws Exception {
        Path path=file(module,name);
        Files.createDirectories(path.getParent());
        Files.writeString(path,"package p;\n"+code);
    }
    @BeforeEach void setup() throws Exception {
        root=temp.toRealPath();
        write("web","Web",WEB);
        write("api","Port","public interface Port {\n void run();\n}");
        write("api","Clock","public interface Clock {\n void tick();\n}");
        write("impl","First",IMPL);
        write("data","Store",STORE);
        write("data","Item",DATA);
    }
    McpToolGateway start(String names) {
        var env=new HashMap<String,String>();
        env.put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        if (names!=null) env.put("ER_MCP_TOOLS",names);
        if (names!=null && names.contains("trace_boundary_flow")) env.put("ER_MCP_TOOL_TIER","advanced");
        gateway=McpServerMain.defaultGateway(env::get,System.err);
        McpServerMain.initializeResult(gateway,null);
        return gateway;
    }
    void index() throws Exception {
        var service=RetrievalRuntimeFactory.localDefault().create(root);
        try { assertThat(service.indexProject(root).freshness()).isEqualTo("FRESH"); }
        finally { service.release(); }
        try(var files=Files.walk(root)) {
            for(Path p:files.toList()) Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(
                    Files.isDirectory(p)?"rwx------":"rw-------"));
        }
        if (gateway==null) start(TOOL);
    }
    JsonNode call(Map<String,Object> args) throws Exception {
        var result=mapper.<JsonNode>valueToTree(gateway.invokeBounded(TOOL,args));
        assertThat(mapper.writeValueAsBytes(result).length).isLessThanOrEqualTo(32768);
        assertThat(result.toString()).doesNotContain(root.toString(),"do-not-copy","snippet","method-only");
        return result;
    }
    void status(JsonNode page,String expected) {
        assertThat(page.path("status").asText()).as(page.toString()).isEqualTo(expected);
        assertThat(page.path("next").asText()).isNotBlank();
        if (!expected.equals("error")) {
            assertThat(page.path("coverage").asText()).isEqualTo("open");
            assertThat(page.path("execution").asText()).isEqualTo("unknown");
            assertThat(page.path("dispatch").asText()).isEqualTo("unknown");
            assertThat(page.path("generation").asText()).isNotEmpty();
            assertThat(page.path("untrusted").asBoolean()).isTrue();
            assertThat(page.path("limits").isArray()).isTrue();
        }
    }
    void refused(JsonNode page,String code) {
        status(page,"error");
        assertThat(page.path("error").asText()).isEqualTo(code);
        assertThat(page.has("candidates")).isFalse();
        assertThat(page.has("handler")).isFalse();
        assertThat(page.toString()).doesNotContain("Item","Web.java","Store","/flow");
    }
    @Test void explicitOnly() throws Exception {
        assertThat(start(null).descriptorFor(TOOL)).isEmpty();
        assertThat(start(TOOL).descriptors().stream().map(d->d.name())).containsExactly(TOOL);
        assertThat(gateway.descriptorFor(TOOL).orElseThrow().maxResponseSize()).isEqualTo(32768);
        assertThat(start(TOOL+",trace_boundary_flow").descriptors().stream().map(d->d.name()))
                .containsExactly(TOOL,"trace_boundary_flow");
        try(var input=getClass().getResourceAsStream("/mcp/agent/"+TOOL+".schema.json")) {
            var schema=mapper.readTree(input);
            assertThat(schema.at("/inputSchema/additionalProperties").asBoolean(true)).isFalse();
            assertThat(schema.at("/inputSchema/properties/evidencePaths/type").asText()).isEqualTo("boolean");
            assertThat(schema.at("/inputSchema/properties/compact/type").asText()).isEqualTo("boolean");
            assertThat(schema.at("/inputSchema/properties/route/maxLength").asInt()).isEqualTo(512);
            assertThat(schema.at("/outputSchema/properties/status/enum").toString()).contains("candidates","no_anchor","error");
        }
    }
    @Test void validateBeforeReading() throws Exception {
        start(TOOL);
        refused(call(Map.of()),"invalid_request");
        refused(call(Map.of("route","/flow")),"invalid_request");
        refused(call(Map.of("verb","GET")),"invalid_request");
        for(Object invalid:List.of("","http://private/","/a?x=y","/a#abc","no","/a b","/\n","/"+"x".repeat(512),4)) {
            refused(call(Map.of("route",invalid,"verb","GET")),"invalid_request");
        }
        for(Object invalid:List.of("get","HEAD","GET ","",1)) {
            refused(call(Map.of("route","/flow","verb",invalid)),"invalid_request");
        }
        refused(call(Map.of("route","/flow","verb","GET","evidencePaths",1)),"invalid_request");
        refused(call(Map.of("route","/flow","verb","GET","other",true)),"invalid_request");
        refused(call(BASIC),"evidence_unavailable");
    }
    @Test void noAnchorForWrongRouteOrVerb() throws Exception {
        index();
        for(String verb:List.of("POST","PUT","DELETE","PATCH")) {
            var page=call(Map.of("route","/flow","verb",verb));
            status(page,"no_anchor");
            assertThat(page.toString()).isEqualTo(call(Map.of("verb",verb,"route","/flow")).toString());
            assertThat(page.path("limits").isArray()).isTrue();
            assertThat(page.has("handler")).isFalse();
            assertThat(page.path("candidates").size()).isZero();
        }
        var page=call(Map.of("route","/unknown","verb","GET"));
        status(page,"no_anchor");
        assertThat(page.toString()).doesNotContain("java.method:","Web.java");
    }
    @Test void ambiguousControllersDoNotSelectOne() throws Exception {
        write("web","Other",WEB.replace("class Web","class Other"));
        index();
        var page=call(FULL);
        status(page,"no_anchor");
        assertThat(page.path("limits").toString()).contains("multiple_anchors");
        assertThat(page.has("handler")).isFalse();
        assertThat(page.toString()).doesNotContain("Web.java","Other.java");
    }
    @Test void requireStableAndFullPublication() throws Exception {
        index();
        var page=call(BASIC);
        status(page,"candidates");
        Files.writeString(file("data","Item"),"\n",StandardOpenOption.APPEND);
        refused(call(BASIC),"evidence_unavailable");
        index();
        refused(call(FULL),"full_index_required");
    }
    @Test void exactCallsAndConditionalPaths() throws Exception {
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page).isEqualTo(call(FULL));
        assertThat(page.at("/handler/id").asText()).isEqualTo("java.method:p.Web#serve()");
        assertThat(page.at("/handler/path").asText()).isEqualTo("web/src/main/java/p/Web.java");
        assertThat(page.at("/handler/line").asInt()).isEqualTo(8);
        assertThat(page.path("endpoint").asText()).isEqualTo("spring.endpoint:p.Web#serve()");
        assertThat(page.get("candidates").size()).isEqualTo(2);
        int line=9;
        for(var branch:page.get("candidates")) {
            assertThat(branch.at("/service/id").asText()).isEqualTo("java.method:p.Port#run()");
            assertThat(branch.at("/service/modulePath").asText()).isEqualTo("api");
            assertThat(branch.at("/implementation/id").asText()).isEqualTo("java.method:p.First#run()");
            assertThat(branch.at("/implementation/line").asInt()).isEqualTo(8);
            assertThat(branch.at("/implementation/modulePath").asText()).isEqualTo("impl");
            assertThat(branch.at("/call/line").asInt()).isEqualTo(line++);
            assertThat(branch.at("/call/modulePath").asText()).isEqualTo("web");
            assertThat(branch.at("/call/callee")).isEqualTo(branch.at("/service/id"));
            assertThat(branch.at("/call/caller")).isEqualTo(page.at("/handler/id"));
            assertThat(branch.at("/call/confidence").asText()).isIn("EXACT","INFERRED");
            assertThat(branch.at("/call/proof").asText()).isNotBlank();
            assertThat(branch.at("/override/source")).isEqualTo(branch.at("/implementation/id"));
            assertThat(branch.at("/override/target")).isEqualTo(branch.at("/service/id"));
            assertThat(branch.at("/override/confidence").asText()).isEqualTo("EXACT");
            assertThat(branch.at("/wiring/markers/0/name").asText()).isEqualTo("Profile");
            assertThat(branch.at("/wiring/markers/0/line").asInt()).isEqualTo(3);
            assertThat(branch.at("/dispatch").asText()).isEqualTo("unknown");
            assertThat(branch.path("paths").size()).isOne();
            var path=branch.at("/paths/0");
            assertThat(path.at("/repository/interface").asText()).isEqualTo("java.interface:p.Store");
            assertThat(path.at("/repository/id").asText()).isEqualTo("springdata.repository:p.Store");
            assertThat(path.at("/repository/line").asInt()).isEqualTo(3);
            assertThat(path.at("/repository/extension").isNull()).isTrue();
            assertThat(path.at("/operation/line").asInt()).isEqualTo(9);
            assertThat(path.at("/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(path.get("operation").fieldNames()).toIterable().containsExactly(
                    "path","line","modulePath","name","caller","confidence","kind","methodResolution",
                    "proof","target","declaration");
            assertThat(path.at("/operation/name").asText()).isEqualTo("fetch");
            assertThat(path.at("/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
            assertThat(path.at("/operation/declaration/line").asInt()).isEqualTo(4);
            assertThat(path.at("/operation/declaration/modulePath").asText()).isEqualTo("data");
            assertThat(path.at("/operation/methodResolution").asText()).isEqualTo("must");
            assertThat(path.at("/field/line").asInt()).isEqualTo(5);
            assertThat(path.at("/field/id").asText()).isEqualTo("java.field:p.First#store");
            assertThat(path.at("/entity/id").asText()).isEqualTo("jpa.entity:p.Item");
            assertThat(path.at("/entity/line").asInt()).isEqualTo(6);
            assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
            assertThat(path.at("/table/line").asInt()).isEqualTo(5);
            assertThat(path.at("/table/modulePath").asText()).isEqualTo("data");
            assertThat(path.get("execution").asText()).isEqualTo("unknown");
            assertThat(path.get("dispatch").asText()).isEqualTo("unknown");
            assertThat(branch.path("stops").size()).isOne();
            assertThat(branch.at("/stops/0/name").asText()).isEqualTo("tick");
            assertThat(branch.at("/stops/0/reason").asText()).isEqualTo("missing_mapping");
        }
        var basic=call(BASIC);
        assertThat(basic).isEqualTo(call(Map.of("route","/flow","verb","GET","evidencePaths",false)));
        assertThat(basic.toString()).doesNotContain("modulePath","\"wiring\"","\"stops\"","declaration","evidencePaths");
        assertThat(basic.path("limits")).isEqualTo(page.path("limits"));
        assertThat(basic.path("limits").toString()).contains("missing_mapping");
    }
    @Test void separateImplementationsAndObservations() throws Exception {
        write("second","Second",IMPL.replace("First","Second").replace("store.fetch()","store.findAll()")
                .replace("clock.tick();","").replace("@Override","@Override @org.springframework.context.annotation.Primary"));
        write("shadow","Shadow",IMPL.replace("First","Shadow").replace("store.fetch()","Store store=null; store.fetch()")
                .replace("clock.tick();",""));
        write("names","Other",IMPL.replace("First","Other").replace("implements Port","").replace("@Override",""));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.get("candidates").size()).isEqualTo(6);
        assertThat(page.toString()).doesNotContain("p.Other");
        int observations=0,shadows=0;
        for(var row:page.get("candidates")) {
            String name=row.at("/implementation/id").asText();
            if(name.contains("Second")) {
                observations++;
                assertThat(row.at("/wiring/markers").size()).isOne();
                assertThat(row.at("/wiring/markers/0/name").asText()).isEqualTo("Profile");
                var op=row.at("/paths/0/operation");
                assertThat(op.path("kind").asText()).isEqualTo("source_observation");
                assertThat(op.fieldNames()).toIterable().containsExactly(
                        "path","line","modulePath","name","caller","hint","kind","methodResolution");
                assertThat(op.path("name").asText()).isEqualTo("findAll");
                assertThat(op.path("hint").asText()).isEqualTo("HEURISTIC");
                assertThat(op.path("methodResolution").asText()).isEqualTo("unresolved");
                assertThat(op.toString()).doesNotContain("declaration","proof","target","confidence");
            }
            if(name.contains("Shadow")) {
                shadows++;
                assertThat(row.get("paths").size()).isZero();
                assertThat(row.get("stops").size()).isZero();
            }
        }
        assertThat(observations).isEqualTo(2);
        assertThat(shadows).isEqualTo(2);
    }
    @Test void withoutExplicitTableNoMapping() throws Exception {
        write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.toString()).doesNotContain("db.table:");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.at("/candidates/0/stops/0/reason").asText()).isEqualTo("missing_mapping");
        assertThat(page.at("/candidates/0/stops/0/name").asText()).isEqualTo("fetch");
    }
    @Test void mergedTypeHintsDoNotCollapseSites() throws Exception {
        write("impl","First",IMPL.replace("store.fetch();","store.findAll();\n        store.count();"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.path("limits").toString()).contains("unverified_operation");
        var stops=page.at("/candidates/0/stops");
        assertThat(stops.size()).isEqualTo(3);
        assertThat(stops.at("/0/name").asText()).isEqualTo("findAll");
        assertThat(stops.at("/0/line").asInt()).isEqualTo(9);
        assertThat(stops.at("/1/name").asText()).isEqualTo("count");
        assertThat(stops.at("/1/line").asInt()).isEqualTo(10);
        assertThat(stops.at("/2/name").asText()).isEqualTo("tick");
    }
    @Test void nestedMapperDoesNotMaskStoredOrObservedRepositoryUse() throws Exception {
        write("impl","First",IMPL.replace("store.fetch();","clock.accept(store.fetch());")
                .replace("clock.tick();","store.findAll(clock.tick());"));
        write("api","Clock","public interface Clock {\n int tick();\n void accept(int input);\n}");
        write("data","Store",STORE.replace("void fetch","int fetch"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.get("candidates").size()).isEqualTo(2);
        for(var row:page.get("candidates")) {
            var paths=row.get("paths");
            assertThat(paths.size()).as(row.toString()).isEqualTo(2);
            assertThat(paths.at("/0/operation/name").asText()).isEqualTo("fetch");
            assertThat(paths.at("/0/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(paths.at("/0/operation/line").asInt()).isEqualTo(9);
            assertThat(paths.at("/0/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
            assertThat(paths.at("/1/operation/name").asText()).isEqualTo("findAll");
            assertThat(paths.at("/1/operation/kind").asText()).isEqualTo("source_observation");
            assertThat(paths.at("/1/operation/line").asInt()).isEqualTo(10);
            assertThat(paths.at("/1/operation").has("target")).isFalse();
            assertThat(row.at("/stops/0/name").asText()).isEqualTo("accept");
            assertThat(row.at("/stops/1/name").asText()).isEqualTo("tick");
            assertThat(row.path("stops").toString()).doesNotContain("db.table","store","fetch","findAll");
        }
    }
    @Test void highFanoutTrimsOnlyWholeCandidates() throws Exception {
        for(int i=0;i<20;i++) {
            String n="More"+i;
            write("extra",n,IMPL.replace("First",n));
        }
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page).isEqualTo(call(FULL));
        var rows=page.get("candidates");
        assertThat(rows.size()).isBetween(1,16);
        assertThat(page.get("limits").toString()).contains("implementations");
        if (rows.size()<16) assertThat(page.get("limits").toString()).contains("bytes");
        var seen=new HashSet<String>();
        for(var row:rows) {
            var impl=row.at("/implementation/id");
            assertThat(impl.asText()).isNotBlank();
            assertThat(row.at("/override/source")).isEqualTo(impl);
            assertThat(row.at("/override/target")).isEqualTo(row.at("/service/id"));
            assertThat(row.at("/call/callee")).isEqualTo(row.at("/service/id"));
            assertThat(row.at("/call/caller")).isEqualTo(page.at("/handler/id"));
            assertThat(row.at("/paths/0/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
            assertThat(row.at("/paths/0/operation/caller")).isEqualTo(impl);
            assertThat(row.at("/stops/0/name").asText()).isEqualTo("tick");
            assertThat(row.at("/stops/0/field/type").asText()).isEqualTo("java.interface:p.Clock");
            assertThat(seen.add(impl.asText()+":"+row.at("/call/line").asInt())).isTrue();
        }
        var brief=call(BASIC);
        status(brief,"candidates");
        assertThat(brief.get("candidates").size()).isEqualTo(16);
        assertThat(brief.path("limits").toString()).contains("implementations");
        assertThat(brief.toString()).doesNotContain("modulePath","\"stops\"");
    }
    @Test void siteAndStopCapsDoNotInventANegative() throws Exception {
        String calls="        store.fetch();\n".repeat(20)+"        clock.tick();\n".repeat(20);
        write("impl","First",IMPL.replace("store.fetch();",calls).replace("            clock.tick();",""));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.get("limits").toString()).contains("paths","stops");
        var first=page.at("/candidates/0");
        assertThat(first.get("paths").size()).isEqualTo(16);
        assertThat(first.get("stops").size()).isEqualTo(16);
        int n=9;
        for(var path:first.get("paths")) {
            assertThat(path.at("/operation/name").asText()).isEqualTo("fetch");
            assertThat(path.at("/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(path.at("/operation/line").asInt()).isEqualTo(n++);
            assertThat(path.at("/entity/id").asText()).isEqualTo("jpa.entity:p.Item");
            assertThat(path.at("/table/id").asText()).endsWith("LOGS");
        }
        for(var stop:first.get("stops")) {
            assertThat(stop.path("name").asText()).isEqualTo("tick");
            assertThat(stop.path("reason").asText()).isEqualTo("missing_mapping");
            assertThat(stop.path("line").asInt()).isGreaterThan(28);
            assertThat(stop.has("target")).isFalse();
            assertThat(stop.has("table")).isFalse();
        }
    }
    @Test void excessiveReceiverWorkFailsClosed() throws Exception {
        write("impl","First",IMPL.replace("store.fetch();","store.fetch();\n".repeat(129)));
        index();
        refused(call(BASIC),"evidence_unavailable");
        refused(call(FULL),"evidence_unavailable");
    }
    @Test void noConcreteCandidateForAbstractImplementation() throws Exception {
        write("impl","First",IMPL.replace("public class","public abstract class"));
        index();
        var page=call(FULL);
        status(page,"no_candidates");
        assertThat(page.path("candidates").isEmpty()).isTrue();
        assertThat(page.at("/handler/id").asText()).isEqualTo("java.method:p.Web#serve()");
        assertThat(page.toString()).doesNotContain("First.java","Profile","fetch","LOGS");
    }
    @Test void abstractServiceAndTestClassOnlyCannotClaimDatabaseReads() throws Exception {
        write("impl","First",IMPL.replace("implements Port","").replace("@Override",""));
        Path test=root.resolve("impl/src/test/java/p/Fixture.java");
        Files.createDirectories(test.getParent());
        Files.writeString(test,"package p;\n"+IMPL.replace("First","Fixture"));
        index();
        var page=call(BASIC);
        status(page,"no_candidates");
        assertThat(page.toString()).doesNotContain("Fixture.java","First.java","Store","fetch","LOGS");
        assertThat(page.path("candidates").size()).isZero();
    }
    @Test void childRepositoryCanSupplyAnExplicitBinding() throws Exception {
        write("data","Store","public interface Store {\n void fetch();\n}");
        write("data","Child",STORE.replace("interface Store extends","interface Child extends Store,")
                .replace("void fetch();",""));
        index();
        var page=call(FULL);
        status(page,"candidates");
        var path=page.at("/candidates/0/paths/0");
        assertThat(path.at("/field/type").asText()).isEqualTo("java.interface:p.Store");
        assertThat(path.at("/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
        assertThat(path.at("/operation/declaration/path").asText()).endsWith("/Store.java");
        assertThat(path.at("/repository/id").asText()).isEqualTo("springdata.repository:p.Child");
        assertThat(path.at("/repository/path").asText()).endsWith("/Child.java");
        assertThat(path.at("/repository/extension/path")).isEqualTo(path.at("/repository/path"));
        assertThat(path.at("/repository/extension/child").asText()).isEqualTo("java.interface:p.Child");
        assertThat(path.at("/repository/extension/parent")).isEqualTo(path.at("/field/type"));
        assertThat(path.at("/entity/id").asText()).isEqualTo("jpa.entity:p.Item");
        assertThat(path.at("/table/id").asText()).endsWith("LOGS");
    }
    @Test void missingRepositoryDoesNotInferAPathFromOtherMappings() throws Exception {
        write("data","Store","public interface Store {\n void fetch();\n}");
        write("data","Independent",STORE.replace("interface Store","interface Independent"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.path("limits").toString()).contains("missing_mapping","missing_persistence_witness");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.at("/candidates/0/stops/0/name").asText()).isEqualTo("fetch");
        assertThat(page.toString()).doesNotContain("Independent","LOGS","Item");
    }
    @Test void additionDeletionAndSymlinkSuppressPreviouslyVerifiedTrace() throws Exception {
        index();
        status(call(BASIC),"candidates");
        write("data","Extra","class Extra {}");
        refused(call(BASIC),"evidence_unavailable");
        Files.delete(file("data","Extra"));
        status(call(BASIC),"candidates");
        Path real=file("data","Store");
        byte[] bytes=Files.readAllBytes(real);
        Files.delete(real);
        refused(call(FULL),"evidence_unavailable");
        Files.write(real,bytes);
        Files.setPosixFilePermissions(real,PosixFilePermissions.fromString("rw-------"));
        status(call(FULL),"candidates");
        Path target=root.resolve("snapshot");
        Files.move(root.resolve("data"),target);
        Files.createSymbolicLink(root.resolve("data"),target);
        refused(call(BASIC),"evidence_unavailable");
    }
    void changeGraph(String relation,java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> edit)
            throws Exception {
        Path graph=root.resolve(".effective-retrieval/graph-snapshot.json");
        JsonNode data;
        try(var in=new java.util.zip.GZIPInputStream(Files.newInputStream(graph))) {
            data=mapper.readTree(in);
        }
        int count=0;
        for(var row:data.path("links")) {
            if (row.path("type").asText().equals(relation)) {
                edit.accept((com.fasterxml.jackson.databind.node.ObjectNode)row);
                count++;
            }
        }
        assertThat(count).as(relation).isPositive();
        try(var out=new java.util.zip.GZIPOutputStream(Files.newOutputStream(graph))) {
            mapper.writeValue(out,data);
        }
    }
    @Test void doNotTrustAChangedGraphWithinTheSamePublication() throws Exception {
        index();
        var before=call(FULL);
        status(before,"candidates");
        assertThat(before.at("/candidates/0/implementation/id").asText()).isEqualTo("java.method:p.First#run()");
        changeGraph("overrides",row->row.put("id","override-drift"));
        refused(call(FULL),"evidence_unavailable");
        refused(call(BASIC),"evidence_unavailable");
        start(TOOL);
        refused(call(FULL),"evidence_unavailable");
    }
    @Test void refuseWrongAnchorEvidenceEvenBeforeFirstRead() throws Exception {
        index();
        changeGraph("spring.endpoint.handled_by",row->{
            var evidence=(com.fasterxml.jackson.databind.node.ObjectNode)row.path("evidence").get(0);
            assertThat(evidence.get("lineStart").asInt()).isEqualTo(7);
            evidence.put("lineStart",6);
            evidence.put("lineEnd",6);
        });
        refused(call(FULL),"evidence_unavailable");
        refused(call(BASIC),"evidence_unavailable");
    }
    @Test void declineUnknownRepositoryProducer() throws Exception {
        index();
        changeGraph("repository_for_entity",row->{
            row.put("producer","fake");
            var evidence=(com.fasterxml.jackson.databind.node.ObjectNode)row.path("evidence").get(0);
            evidence.put("producer","fake");
        });
        refused(call(FULL),"evidence_unavailable");
        refused(call(BASIC),"evidence_unavailable");
    }
    @Test void wrongMappingFileIsNotEvidence() throws Exception {
        index();
        changeGraph("maps_to",row->{
            var evidence=(com.fasterxml.jackson.databind.node.ObjectNode)row.path("evidence").get(0);
            evidence.put("sourcePath","data/src/main/java/p/Store.java");
        });
        refused(call(FULL),"evidence_unavailable");
        refused(call(BASIC),"evidence_unavailable");
    }
    @Test void missingOverrideIsNotInferredByName() throws Exception {
        write("impl","First",IMPL.replace("implements Port","").replace("@Override",""));
        index();
        var brief=call(BASIC);
        var page=call(FULL);
        status(brief,"no_candidates");
        status(page,"no_candidates");
        assertThat(brief.at("/handler/line").asInt()).isEqualTo(8);
        assertThat(page.at("/handler/modulePath").asText()).isEqualTo("web");
        assertThat(page.get("candidates").size()).isZero();
        assertThat(page.toString()).doesNotContain("First","wiring","fetch","Item","LOGS");
        assertThat(page.has("stops")).isFalse();
    }
    @Test void conflictingParameterImportsAreNotAnOverride() throws Exception {
        write("api","Port","import one.Value;\npublic interface Port {\n void run(Value v);\n}");
        write("web","Web",WEB.replace("port.run()","port.run(null)"));
        write("impl","First","import two.Value;\n"+IMPL.replace("run()","run(Value v)"));
        write("one","Value","class Value {}");
        index();
        var page=call(FULL);
        status(page,"no_candidates");
        assertThat(page.at("/handler/id").asText()).isEqualTo("java.method:p.Web#serve()");
        assertThat(page.get("candidates").size()).isZero();
        assertThat(page.toString()).doesNotContain("First","LOGS");
    }
    @Test void ignoreAppropriatelyNamedMethodAnnotations() throws Exception {
        write("impl","First",IMPL.replace("@Profile(\"do-not-copy\")","")
                .replace("@Override","@Override @Profile(\"method-only\")"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        for(var candidate:page.get("candidates")) {
            assertThat(candidate.at("/wiring/status").asText()).isEqualTo("none_observed");
            assertThat(candidate.at("/wiring/markers").size()).isZero();
            assertThat(candidate.at("/paths/0/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(candidate.get("dispatch").asText()).isEqualTo("unknown");
        }
        assertThat(page.toString()).doesNotContain("Profile","method-only","do-not-copy");
    }
    @Test void conditionAndPreferenceDoNotSelectAnActiveBean() throws Exception {
        String annotations="@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name=\"do-not-copy\")\n"
                +"@org.springframework.beans.factory.annotation.Qualifier(\"method-only\")\n"
                +"@org.springframework.context.annotation.Primary\n";
        write("impl","Preferred",IMPL.replace("First","Preferred").replace("public class",annotations+"public class"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        assertThat(page.path("candidates").size()).isEqualTo(4);
        int preferred=0;
        for(var row:page.get("candidates")) {
            String owner=row.at("/implementation/id").asText();
            if (owner.contains("Preferred")) {
                preferred++;
                assertThat(row.at("/wiring/markers").findValuesAsText("name"))
                        .containsExactly("Profile","ConditionalOnProperty","Qualifier","Primary");
                assertThat(row.at("/wiring/markers/1/line").asInt()).isEqualTo(4);
                assertThat(row.at("/wiring/markers/2/line").asInt()).isEqualTo(5);
                assertThat(row.at("/wiring/markers/3/line").asInt()).isEqualTo(6);
            } else {
                assertThat(owner).contains("First#run");
                assertThat(row.at("/wiring/markers").size()).isOne();
            }
            assertThat(row.path("dispatch").asText()).isEqualTo("unknown");
            assertThat(row.at("/paths/0/dispatch").asText()).isEqualTo("unknown");
        }
        assertThat(preferred).isEqualTo(2);
    }
    @Test void reportAmbiguousSitesAlongsideProvedPath() throws Exception {
        write("impl","First",IMPL.replace("clock.tick();","store.findAll(); store.count();"));
        index();
        var brief=call(BASIC);
        status(brief,"candidates");
        assertThat(brief.path("limits").toString()).contains("unverified_operation");
        assertThat(brief.at("/candidates/0/paths").size()).isOne();
        assertThat(brief.at("/candidates/0/paths/0/operation/name").asText()).isEqualTo("fetch");
        assertThat(brief.toString()).doesNotContain("findAll","count","\"stops\"");
        var detailed=call(FULL);
        assertThat(detailed.path("limits")).isEqualTo(brief.path("limits"));
        for(var row:detailed.path("candidates")) {
            assertThat(row.path("paths").size()).isOne();
            assertThat(row.at("/paths/0/operation/name").asText()).isEqualTo("fetch");
            var stops=row.get("stops");
            assertThat(stops.size()).isEqualTo(2);
            assertThat(stops.at("/0/name").asText()).isEqualTo("findAll");
            assertThat(stops.at("/1/name").asText()).isEqualTo("count");
            for(var item:stops) {
                assertThat(item.path("line").asInt()).isEqualTo(10);
                assertThat(item.path("kind").asText()).isEqualTo("unresolved");
                assertThat(item.path("reason").asText()).isEqualTo("unverified_operation");
                assertThat(item.at("/field/id").asText()).isEqualTo("java.field:p.First#store");
                assertThat(item.toString()).doesNotContain("proof","confidence","target","db.table");
            }
        }
    }
    @Test void explicitThisDoesNotShadowOtherCalls() throws Exception {
        write("impl","First",IMPL.replace("clock.tick();","this.store.fetch();"));
        index();
        var page=call(FULL);
        status(page,"candidates");
        for(var row:page.get("candidates")) {
            var paths=row.get("paths");
            assertThat(paths.size()).as(row.toString()).isEqualTo(2);
            assertThat(paths.at("/0/operation/line").asInt()).isEqualTo(9);
            assertThat(paths.at("/1/operation/line").asInt()).isEqualTo(10);
            for(var path:paths) {
                assertThat(path.at("/operation/target").asText()).isEqualTo("java.method:p.Store#fetch()");
                assertThat(path.at("/field/id").asText()).isEqualTo("java.field:p.First#store");
            }
        }
    }

    @Test void scopedRouteIsNeverACurrentBindingClaim() throws Exception {
        index();
        var args=new HashMap<>(FULL);
        args.put("verification","sites");
        var page=call(args);
        status(page,"candidates");
        assertThat(page.path("verification").asText()).isEqualTo("sites");
        assertThat(page.path("currentComplete").asText()).isEqualTo("unknown");
        assertThat(page.path("resolution").asText()).isEqualTo("indexed");
        assertThat(page.path("indexedComplete").asBoolean(true)).isFalse();
        assertThat(page.path("candidates")).isEqualTo(call(FULL).path("candidates"));
        assertThat(page.toString()).doesNotContain("sourceRef");
        Files.writeString(root.resolve("application.properties"),"spring.profiles.active=other");
        assertThat(call(args)).isEqualTo(page);
        write("impl","First",IMPL.replace("@Profile(\"do-not-copy\")","@Profile(\"new\")"));
        refused(call(args),"evidence_unavailable");
        args.put("verification","indexed");
        refused(call(args),"invalid_request");
        args.put("verification","strict");
        refused(call(args),"evidence_unavailable");
    }
    static final Map<String,Object> COMPACT=Map.of("route","/flow","verb","GET","compact",true);

    private void sameFields(JsonNode actual,JsonNode original,String... fields) {
        for(String field:fields) {
            assertThat(actual.has(field)).as(field).isTrue();
            assertThat(actual.get(field)).as(field).isEqualTo(original.get(field));
        }
    }
    @Test void compactTraceIsOptInAndSmaller() throws Exception {
        index();
        var standard=call(BASIC);
        var small=call(COMPACT);
        status(small,"candidates");
        assertThat(small.path("compact").asBoolean()).isTrue();
        assertThat(call(COMPACT)).isEqualTo(small);
        assertThat(call(Map.of("route","/flow","verb","GET","compact",false))).isEqualTo(standard);
        assertThat(call(Map.of("route","/flow","verb","GET","compact",false,"evidencePaths",true))).isEqualTo(call(FULL));
        assertThat(standard.has("compact")).isFalse();
        assertThat(mapper.writeValueAsBytes(small).length*10)
                .isLessThanOrEqualTo(mapper.writeValueAsBytes(standard).length*7);
        sameFields(small,standard,"route","verb","generation","limits","status","coverage","untrusted","execution","dispatch");
        sameFields(small.path("handler"),standard.path("handler"),"path","line","name");
        assertThat(small.has("endpoint")).isFalse();
        assertThat(small.toString()).doesNotContain("caller","proof","callee","override","java.field:");
        assertThat(small.path("candidates").size()).isEqualTo(2);
        for(int i=0;i<2;i++) {
            var a=small.at("/candidates/"+i);
            var b=standard.at("/candidates/"+i);
            sameFields(a,b,"dispatch");
            sameFields(a.path("call"),b.path("call"),"line","column","path","confidence");
            for(String key:List.of("implementation","service"))
                sameFields(a.path(key),b.path(key),"path","line","name");
            assertThat(a.path("paths").size()).isOne();
            var path=a.at("/paths/0");
            var full=b.at("/paths/0");
            sameFields(path,full,"execution","dispatch");
            for(String key:List.of("entity","repository","table","operation"))
                sameFields(path.get(key),full.get(key),"path","line");
            sameFields(path.get("operation"),full.get("operation"),"name","target","kind","methodResolution","confidence");
            sameFields(path.get("table"),full.get("table"),"id","mappingLine");
        }
    }
    @Test void compactInputAndErrors() throws Exception {
        start(TOOL);
        for(Object value:List.of(1,"true",List.of(),Map.of()))
            refused(call(Map.of("route","/flow","verb","GET","compact",value)),"invalid_request");
        refused(call(Map.of("route","/flow","verb","GET","compact",true,"evidencePaths",true)),"invalid_request");
        refused(call(COMPACT),"evidence_unavailable");
        index();
        var sites=call(Map.of("route","/flow","verb","GET","compact",true,"verification","sites"));
        status(sites,"candidates");
        assertThat(sites.path("verification").asText()).isEqualTo("sites");
        assertThat(sites.path("currentComplete").asText()).isEqualTo("unknown");
        assertThat(sites.path("resolution").asText()).isEqualTo("indexed");
        Files.writeString(file("data","Item")," ",StandardOpenOption.APPEND);
        refused(call(COMPACT),"evidence_unavailable");
    }
    @Test void compactLeavesObservationsUnresolved() throws Exception {
        write("impl","First",IMPL.replace("store.fetch()","store.findAll()").replace("clock.tick();",""));
        index();
        var small=call(COMPACT);
        status(small,"candidates");
        var op=small.at("/candidates/0/paths/0/operation");
        assertThat(op.path("name").asText()).isEqualTo("findAll");
        assertThat(op.path("kind").asText()).isEqualTo("source_observation");
        assertThat(op.path("methodResolution").asText()).isEqualTo("unresolved");
        assertThat(op.path("hint").asText()).isEqualTo("HEURISTIC");
        assertThat(op.toString()).doesNotContain("target","confidence");
    }
    @Test void compactMissingMappingAndAmbiguity() throws Exception {
        write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        index();
        var partial=call(COMPACT);
        status(partial,"candidates");
        assertThat(partial.at("/candidates/0/paths").isEmpty()).isTrue();
        assertThat(partial.path("limits").toString()).contains("missing_persistence_witness","missing_mapping");
        assertThat(partial.toString()).doesNotContain("db.table:");
    }
    @Test void compactMultipleAnchorsNeverSelectOne() throws Exception {
        write("web","Other",WEB.replace("class Web","class Other"));
        index();
        var small=call(COMPACT);
        status(small,"no_anchor");
        assertThat(small.path("limits").toString()).contains("multiple_anchors");
        assertThat(small.has("handler")).isFalse();
        assertThat(small.path("candidates").isEmpty()).isTrue();
    }

    @Test void wildcardTableTrace() throws Exception {
        write("data","Item",DATA.replace("import jakarta.persistence.Table;","import javax.persistence.*;\nimport java.util.*;"));
        index();
        for(var args:List.of(BASIC,COMPACT,FULL)) {
            var page=call(args);
            status(page,"candidates");
            var table=page.at("/candidates/0/paths/0/table");
            assertThat(table.path("line").asInt()).isEqualTo(6);
            assertThat(table.path("path").asText()).isEqualTo("data/src/main/java/p/Item.java");
            assertThat(table.path("id").asText()).endsWith(";table=u:LOGS");
        }
        Files.writeString(file("data","Item")," ",StandardOpenOption.APPEND);
        refused(call(COMPACT),"evidence_unavailable");
    }
    @Test void wildcardTablePackageShadow() throws Exception {
        write("data","Item",DATA.replace("import jakarta.persistence.Table;","import jakarta.persistence.*;"));
        write("data","Table","public @interface Table { String name(); }");
        index();
        var page=call(COMPACT);
        status(page,"candidates");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.path("limits").toString()).contains("missing_mapping");
    }

    @Test void literalRouteOutranksTemplateOnlyForExactStoredPath() throws Exception {
        write("web","Other",WEB.replace("class Web","class Other").replace("/flow","/{id}"));
        index();
        for(var args:List.of(BASIC,COMPACT,FULL)) {
            var result=call(args);
            status(result,"candidates");
            assertThat(call(args)).isEqualTo(result);
            assertThat(result.at("/handler/path").asText()).endsWith("/Web.java");
            assertThat(result.toString()).doesNotContain("Other.java","multiple_anchors");
            assertThat(result.get("limits").toString()).contains("less_specific_anchors");
            assertThat(result.at("/candidates/0/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
        }
        var slash=call(Map.of("route","/flow/","verb","GET"));
        status(slash,"no_anchor");
        assertThat(slash.get("limits").toString()).contains("multiple_anchors");
        refused(call(Map.of("route","/flow","verb","GET","verification","indexed")),"invalid_request");
        Files.writeString(file("web","Web")," ",StandardOpenOption.APPEND);
        refused(call(BASIC),"evidence_unavailable");
    }

    @Test void competingTemplatesDoNotSelectAService() throws Exception {
        write("web","Web",WEB.replace("/flow","/{name}"));
        write("web","Other",WEB.replace("class Web","class Other").replace("/flow","/{id}"));
        index();
        for(var args:List.of(BASIC,COMPACT,FULL)) {
            var response=call(args);
            status(response,"no_anchor");
            assertThat(response.get("limits").toString()).contains("multiple_anchors");
            assertThat(response.has("handler")).isFalse();
            assertThat(response.get("candidates").size()).isZero();
            assertThat(response.toString()).doesNotContain("Web.java","Other.java","less_specific_anchors");
        }
    }

    private void withLombok() throws Exception {
        write("data", "Item", DATA.replace("import jakarta.persistence.Table;",
                "import lombok.*;\nimport jakarta.persistence.*;"));
    }

    @Test void lombokAndPersistenceOnIndexedEntity() throws Exception {
        withLombok();
        index();
        for (var args : List.of(BASIC, COMPACT, FULL)) {
            var page = call(args);
            status(page, "candidates");
            var table = page.at("/candidates/0/paths/0/table");
            assertThat(table.path("line").asInt()).isEqualTo(6);
            assertThat(table.path("path").asText()).isEqualTo("data/src/main/java/p/Item.java");
            assertThat(table.path("id").asText()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:LOGS");
        }
        Files.writeString(file("data", "Item"), " ", StandardOpenOption.APPEND);
        refused(call(COMPACT), "evidence_unavailable");
    }

    @Test void indexedLombokTableCannotBeTreatedAsPersistence() throws Exception {
        withLombok();
        Path shadow = root.resolve("data/src/main/java/lombok/Table.java");
        Files.createDirectories(shadow.getParent());
        Files.writeString(shadow, "package lombok;\npublic @interface Table { String name(); }");
        index();
        var page = call(COMPACT);
        status(page, "candidates");
        assertThat(page.at("/candidates/0/paths").size()).isZero();
        assertThat(page.path("limits").toString()).contains("missing_mapping");
    }

    @Test void emptyNeighborBelongsToThePublishedInventory() throws Exception {
        var path=Files.createFile(file("web","Empty"));
        index();
        var first=call(BASIC);
        status(first,"candidates");
        assertThat(first.toString()).doesNotContain("Empty.java");
        assertThat(call(BASIC)).isEqualTo(first);
        var sites=new HashMap<>(FULL);
        sites.put("verification","sites");
        var original=call(sites);
        status(original,"candidates");
        Files.writeString(path,"class Added {}");
        refused(call(BASIC),"evidence_unavailable");
        assertThat(call(sites)).isEqualTo(original);
        Files.delete(path);
        refused(call(BASIC),"evidence_unavailable");
        Files.createSymbolicLink(path,file("web","Web"));
        refused(call(BASIC),"evidence_unavailable");
    }

    @Test void extraEmptyFileCannotHideInTheTree() throws Exception {
        index();
        status(call(BASIC),"candidates");
        Files.createFile(file("web","Extra"));
        refused(call(BASIC),"evidence_unavailable");
    }

    static final Map<String,Object> INVESTIGATE=Map.of("verb","GET","route","/flow","investigation",true);

    private void site(JsonNode node,String expected,int line) {
        assertThat(node.path("path").asText()).isEqualTo(expected);
        assertThat(node.path("line").asInt()).isEqualTo(line);
    }

    @Test void orderedInvestigationEvidence() throws Exception {
        write("data","Item",DATA.replace("name = \"logs\"","name =\n    \"Event_Log\""));
        index();
        var page=call(INVESTIGATE);
        status(page,"candidates");
        assertThat(page.toString()).isEqualTo(call(INVESTIGATE).toString());
        assertThat(page.path("investigation").asBoolean()).isTrue();
        assertThat(page.path("sql").textValue()).isEqualTo("unknown");
        assertThat(page.path("backingStore").textValue()).isEqualTo("unknown");
        assertThat(page.path("observedBranches").intValue()).isEqualTo(2);
        assertThat(page.path("observedPaths").intValue()).isEqualTo(2);
        assertThat(page.path("omittedBranches").asInt(-1)).isZero();
        assertThat(page.path("omittedPaths").asInt(-1)).isZero();
        assertThat(page.path("candidates").size()).isEqualTo(2);
        site(page.get("handler"),"web/src/main/java/p/Web.java",8);
        for(int i=0;i<2;i++) {
            var branch=page.path("candidates").get(i);
            site(branch.get("call"),"web/src/main/java/p/Web.java",9+i);
            site(branch.get("implementation"),"impl/src/main/java/p/First.java",8);
            assertThat(branch.at("/service/name").asText()).isEqualTo("run");
            assertThat(branch.at("/call/confidence").asText()).isIn("EXACT","INFERRED");
            assertThat(branch.get("paths").size()).isOne();
            var path=branch.at("/paths/0");
            site(path.get("operation"),"impl/src/main/java/p/First.java",9);
            site(path.get("repository"),"data/src/main/java/p/Store.java",3);
            site(path.get("table"),"data/src/main/java/p/Item.java",6);
            assertThat(path.get("ref")).isEqualTo(mapper.valueToTree(Map.of("branch",i,"path",0)));
            assertThat(path.get("answer")).isEqualTo(mapper.readTree("""
                {"verb":"GET","route":"/flow","handler":"serve","service":"run","operation":"fetch",
                 "operationKind":"stored_call","repository":"springdata.repository:p.Store","table":"Event_Log"}
                """));
            assertThat(path.at("/table/id").asText()).endsWith("table=u:EVENT_LOG");
            assertThat(path.at("/operation/methodResolution").asText()).isEqualTo("must");
        }
        for(var request:List.of(BASIC,FULL,COMPACT)) {
            var copy=new HashMap<>(request);
            copy.put("investigation",false);
            assertThat(call(request).toString()).isEqualTo(call(copy).toString());
            assertThat(call(request).toString()).doesNotContain("Event_Log","investigation","observedBranches");
        }
    }

    @Test void incompatibleOrInvalidModesRefuseBeforeBinding() throws Exception {
        start(TOOL);
        for(Object bad:List.of(1,"true",List.of())) {
            refused(call(Map.of("verb","GET","route","/flow","investigation",bad)),"invalid_request");
        }
        for(String key:List.of("compact","evidencePaths","verification")) {
            var request=new HashMap<>(INVESTIGATE);
            request.put(key,key.equals("verification")?"sites":true);
            refused(call(request),"invalid_request");
        }
        try(var input=getClass().getResourceAsStream("/mcp/agent/"+TOOL+".schema.json")) {
            var schema=mapper.readTree(input);
            assertThat(schema.at("/inputSchema/properties/investigation/type").asText()).isEqualTo("boolean");
            for(String key:List.of("observedBranches","observedPaths","omittedBranches","omittedPaths"))
                assertThat(schema.at("/outputSchema/properties/"+key+"/type").asText()).isEqualTo("integer");
        }
        refused(call(INVESTIGATE),"evidence_unavailable");
    }

    @Test void partialInvestigationAndChangedSources() throws Exception {
        write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        index();
        var page=call(INVESTIGATE);
        status(page,"candidates");
        assertThat(page.get("candidates").size()).isEqualTo(2);
        assertThat(page.path("observedPaths").asInt(-1)).isZero();
        assertThat(page.toString()).doesNotContain("\"answer\"");
        assertThat(page.get("limits").toString()).contains("missing_persistence_witness");
        Files.writeString(file("data","Item"),"\n",StandardOpenOption.APPEND);
        refused(call(INVESTIGATE),"evidence_unavailable");
        index();
        refused(call(INVESTIGATE),"full_index_required");
    }

    @Test void investigationHonorsTraversalAndByteLimitsTogether() throws Exception {
        for(int i=0;i<20;i++) write("extra","More"+i,IMPL.replace("First","More"+i));
        index();
        var request=new HashMap<>(INVESTIGATE);
        request.put("verification","strict");
        var page=call(request);
        status(page,"candidates");
        assertThat(page.path("verification").asText()).isEqualTo("strict");
        assertThat(page.path("indexedComplete").asBoolean(true)).isFalse();
        assertThat(page.path("currentComplete").asText()).isEqualTo("unknown");
        assertThat(mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(6144);
        assertThat(page.get("limits").toString()).contains("implementations","bytes");
        assertThat(page.path("observedBranches").intValue()).isEqualTo(16);
        assertThat(page.path("observedPaths").intValue()).isEqualTo(16);
        int shown=page.get("candidates").size();
        assertThat(shown).isBetween(1,15);
        assertThat(page.path("omittedBranches").intValue()).isEqualTo(16-shown);
        assertThat(page.path("omittedPaths").intValue()).isEqualTo(16-shown);
        for(int i=0;i<shown;i++) {
            var paths=page.at("/candidates/"+i+"/paths");
            assertThat(paths.size()).isOne();
            assertThat(paths.at("/0/ref/branch").asInt(-1)).isEqualTo(i);
            assertThat(paths.at("/0/ref/path").asInt(-1)).isZero();
            assertThat(paths.at("/0/answer/table").textValue()).isEqualTo("logs");
        }
        assertThat(page.toString()).doesNotContain("unique");
    }

    @Test void ambiguousHandlersNeverSupplyAnswers() throws Exception {
        write("web","Other",WEB.replace("class Web","class Other"));
        index();
        var page=call(INVESTIGATE);
        status(page,"no_anchor");
        assertThat(page.path("observedBranches").asInt(-1)).isZero();
        assertThat(page.path("candidates").size()).isZero();
        assertThat(page.get("limits").toString()).contains("multiple_anchors");
        assertThat(page.has("handler")).isFalse();
    }

    @Test void concreteReceiverAndObservationKeepTheirAuthority() throws Exception {
        write("web","Web",ConcretePathsTest.SINGLE);
        write("impl","Direct",ConcretePathsTest.DIRECT.replace("store.fetch();","store.findAll();"));
        index();
        var result=call(INVESTIGATE);
        status(result,"candidates");
        assertThat(result.get("candidates").size()).isOne();
        var branch=result.at("/candidates/0");
        assertThat(branch.get("implementation")).isEqualTo(branch.get("service"));
        site(branch.get("direct"),"impl/src/main/java/p/Direct.java",3);
        var path=branch.at("/paths/0");
        assertThat(path.at("/answer/operation").textValue()).isEqualTo("findAll");
        assertThat(path.at("/answer/operationKind").textValue()).isEqualTo("source_observation");
        assertThat(path.at("/operation/methodResolution").textValue()).isEqualTo("unresolved");
        assertThat(path.at("/operation/hint").textValue()).isEqualTo("HEURISTIC");
        assertThat(path.path("operation").has("target")).isFalse();
        site(path.get("operation"),"impl/src/main/java/p/Direct.java",7);
    }

    @Test void repeatedBranchesDoNotBorrowOtherOperations() throws Exception {
        write("web","Web",MethodChainsTest.SINGLE);
        write("data","Invoice",DATA.replace("Item","Invoice").replace("logs","Invoices"));
        write("data","Billing",STORE.replace("Store","Billing").replace("Item","Invoice"));
        write("extra","Other",IMPL.replace("First","Other").replace("Store store","Billing store")
                .replace("store.fetch();","store.count();"));
        index();
        var result=call(INVESTIGATE);
        status(result,"candidates");
        assertThat(result.path("observedBranches").intValue()).isEqualTo(2);
        assertThat(result.path("omittedBranches").asInt(-1)).isZero();
        var rows=new TreeMap<String,String>();
        for(var branch:result.path("candidates")) {
            var path=branch.at("/paths/0");
            var answer=path.get("answer");
            String impl=branch.at("/implementation/path").textValue();
            assertThat(path.at("/operation/path").textValue()).isEqualTo(impl);
            assertThat(path.at("/operation/kind")).isEqualTo(answer.path("operationKind"));
            assertThat(path.at("/operation/name")).isEqualTo(answer.path("operation"));
            assertThat(path.at("/repository/path").textValue()).isEqualTo("data/src/main/java/p/"
                    +answer.path("repository").asText().substring("springdata.repository:p.".length())+".java");
            rows.put(impl,answer.path("table").asText()+"."+answer.path("operation").asText());
        }
        assertThat(rows).isEqualTo(Map.of("impl/src/main/java/p/First.java","logs.fetch",
                "extra/src/main/java/p/Other.java","Invoices.count"));
    }

    @Test void explicitFalseModesDoNotOverrideStrictInvestigation() throws Exception {
        index();
        var flags=new HashMap<>(INVESTIGATE);
        flags.put("compact",false);
        flags.put("evidencePaths",false);
        assertThat(call(flags)).isEqualTo(call(INVESTIGATE));
        flags.put("route","/does-not-exist");
        var absent=call(flags);
        status(absent,"no_anchor");
        assertThat(absent.path("observedPaths").asInt(-1)).isZero();
        assertThat(absent.path("omittedBranches").asInt(-1)).isZero();
        assertThat(absent.has("handler")).isFalse();
        assertThat(absent.get("candidates").size()).isZero();
    }
}
