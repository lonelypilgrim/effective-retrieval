package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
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
class AgentNavigationCatalogTest {
    @TempDir Path temp;
    static final String NAV="navigate_java",CHANGE="find_change_tests";
    static final String ALL="er_lookup,navigate_java,find_change_tests,open_source,cite_source";
    static final String FILE="alpha/src/test/java/alpha/ApiTest.java";
    static final String API="alpha/src/main/java/alpha/Api.java";
    static final String ID="test.junit.method:alpha.ApiTest#repeats";
    static final String ZERO="java.method:alpha.Api#save()";
    static final String INT="java.method:alpha.Api#save(int)";
    static final String SOURCE="""
            package MOD;
            public class Api {
                public static void save() {}
                public static void save(int n) {}
                public static void submit() {
                    save();
                }
                public static void untouched() {}
            }
            """;
    static final String TEST="""
            package MOD;
            import org.junit.jupiter.api.Test;
            class ApiTest {
                @Test
                void repeats() {
                    // Api.save();
                    Api.save();
                    Api.save();
                    Api.save(1);
                }
                @Test
                void indirect() {
                    Api.submit();
                }
                void helper() { Api.save(); }
                @Test
                void helperTest() { helper(); }
            }
            """;
    Path root;
    McpToolGateway gateway;
    ObjectMapper mapper=new ObjectMapper();
    @BeforeEach void setup() throws Exception {
        root=temp.toRealPath();
        for(String module:List.of("alpha","beta")) {
            write(API.replace("alpha",module),SOURCE.replace("MOD",module));
            write(FILE.replace("alpha",module),TEST.replace("MOD",module));
        }
        secure();
        start(ALL);
    }
    void write(String name,String text) throws Exception {
        var file=root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file,text);
    }
    void secure() throws Exception {
        try(var files=Files.walk(root)) {
            for(Path p:files.toList()) Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(
                    Files.isDirectory(p)?"rwx------":"rw-------"));
        }
    }
    void start(String names) {
        var env=Map.of("ER_MCP_TOOLS",names,"EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        gateway=McpServerMain.defaultGateway(env::get,System.err);
        McpServerMain.initializeResult(gateway,null);
        assertThat(gateway.descriptors().stream().map(d->d.name())).containsExactly(names.split(","));
    }
    void index() throws Exception {
        var service=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(service.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { service.release(); }
        secure();
    }
    JsonNode call(String tool,Object... fields) {
        var args=new LinkedHashMap<String,Object>();
        for(int i=0;i<fields.length;i+=2) args.put((String)fields[i],fields[i+1]);
        var page=mapper.<JsonNode>valueToTree(gateway.invokeBounded(tool,args));
        int limit=args.get("maxBytes") instanceof Integer n && n>=1024?n:8192;
        assertThat(page.toString().getBytes(UTF_8).length).isLessThanOrEqualTo(limit);
        assertThat(page.toString()).doesNotContain(root.toString(),".effective-retrieval");
        return page;
    }
    JsonNode nav(Object... args) {return call(NAV,args);}
    JsonNode changes(Object... args) {return call(CHANGE,args);}
    void status(JsonNode page,String expected) {
        assertThat(page.path("status").asText()).as(page.toString()).isEqualTo(expected);
    }
    void refused(JsonNode page,String code) {
        status(page,"error");
        assertThat(page.path("error").asText()).as(page.toString()).isEqualTo(code);
        assertThat(page.path("next").asText()).isNotBlank();
        assertThat(page.toString()).doesNotContain("sourceRef","Api.java","ApiTest.java");
    }
    String preview(String file) {
        var p=call("er_lookup","mode","file","references",true,"query",file);
        assertThat(p.at("/rows/0/path").asText()).as(p.toString()).isEqualTo(file);
        assertThat(p.at("/rows/0/sourceRole").asText()).isEqualTo("preview");
        return p.at("/rows/0/sourceRef").asText();
    }
    @Test void fileAndTestConstraintsIntersect() throws Exception {
        index();
        var ambiguous=nav("test","repeats");
        status(ambiguous,"ambiguous");
        assertThat(ambiguous.path("choices").size()).isEqualTo(2);
        assertThat(ambiguous.at("/choices/0/id").asText()).isEqualTo(ID);
        assertThat(ambiguous.toString()).doesNotContain("sourceRef");
        var ref=preview(FILE);
        var page=nav("fileRef",ref,"test","repeats","name","save");
        status(page,"verified");
        assertThat(page.path("rows").size()).isEqualTo(4);
        assertThat(page.at("/rows/0/line").asInt()).isEqualTo(5);
        assertThat(page.at("/rows/0/id").asText()).isEqualTo(ID);
        assertThat(page.at("/rows/1/id").asText()).isEqualTo(ZERO);
        assertThat(page.at("/rows/2/id").asText()).isEqualTo(ZERO);
        assertThat(page.at("/rows/3/id").asText()).isEqualTo(INT);
        assertThat(page.at("/rows/1/line").asInt()).isEqualTo(7);
        assertThat(page.at("/rows/2/line").asInt()).isEqualTo(8);
        assertThat(page.at("/rows/3/line").asInt()).isEqualTo(9);
        assertThat(page.path("truncated").asBoolean(true)).isFalse();
        status(nav("fileRef",preview(FILE.replace("alpha","beta")),"test",ID),"no_confirmed_test");
        assertThat(nav("test",ID).path("rows").size()).isOne();
        status(nav("test","missing"),"no_confirmed_test");
    }
    void trust(JsonNode page) {
        status(page,"verified");
        assertThat(page.path("execution").asText()).isEqualTo("unknown");
        assertThat(page.path("dispatch").asText()).isEqualTo("unknown");
        assertThat(page.path("coverage").asText()).isEqualTo("open");
        assertThat(page.path("generation").asText()).isNotBlank();
        assertThat(page.path("untrusted").asBoolean()).isTrue();
    }
    void check(JsonNode row,String role,int line,String path) throws Exception {
        assertThat(row.path("sourceRole").asText()).isEqualTo(role);
        assertThat(row.path("line").asInt()).isEqualTo(line);
        assertThat(row.path("path").asText()).isEqualTo(path);
        String ref=row.path("sourceRef").asText();
        assertThat(ref).matches("[a-f0-9]{32}");
        var opened=call("open_source","ref",ref,"before",0,"after",0);
        status(opened,"source");
        assertThat(opened.path("line").asInt()).isEqualTo(line);
        assertThat(opened.path("path").asText()).isEqualTo(path);
        assertThat(opened.at("/lines/0").asText()).isEqualTo(Files.readAllLines(root.resolve(path)).get(line-1));
        var cited=call("cite_source","ref",ref,"role",role);
        status(cited,"citation");
        assertThat(cited.path("snippet")).isEqualTo(opened.at("/lines/0"));
        assertThat(cited.path("line").asInt()).isEqualTo(line);
        assertThat(cited.path("role").asText()).isEqualTo(role);
        assertThat(cited.path("id")).isEqualTo(row.get(role.equals("call")?"caller":"id"));
        if (role.equals("call")) {
            assertThat(cited.path("column")).isEqualTo(row.get("column"));
            assertThat(cited.path("proof")).isEqualTo(row.get("proof"));
            assertThat(cited.path("callee")).isEqualTo(row.get("id"));
        }
        refused(call("cite_source","ref",ref,"role",role.equals("test")?"call":"test"),"stale_reference");
        refused(nav("fileRef",ref,"name","save"),"stale_reference");
    }
    @Test void exactOpensAndRoleChecks() throws Exception {
        index();
        var page=nav("test",ID,"name","save");
        trust(page);
        var rows=page.get("rows");
        check(rows.get(0),"test",5,FILE);
        check(rows.get(1),"call",7,FILE);
        check(rows.get(2),"call",8,FILE);
        check(rows.get(3),"call",9,FILE);
        assertThat(rows.get(0).path("kind").asText()).isEqualTo("test_declaration");
        assertThat(rows.get(0).path("end").asInt()).isEqualTo(10);
        for(int i=1;i<=3;i++) {
            var row=rows.get(i);
            assertThat(row.path("kind").asText()).isEqualTo("invocation");
            assertThat(row.path("caller").asText()).isEqualTo("java.method:alpha.ApiTest#repeats()");
            assertThat(row.path("column").asInt()).isEqualTo(13);
            assertThat(row.path("test").asBoolean()).isTrue();
            assertThat(row.path("snippet").asText()).startsWith("        Api.save(");
        }
        assertThat(rows.findValuesAsText("sourceRef")).doesNotHaveDuplicates();
        var declaration=nav("test",ID);
        assertThat(declaration.path("rows").size()).isOne();
        check(declaration.at("/rows/0"),"test",5,FILE);
        assertThat(nav("test",ID,"name","submit").path("rows").size()).isOne();
    }
    @Test void scopedMethodDeclarationsAndDistinctCalls() throws Exception {
        index();
        var p=preview(API);
        var methods=nav("fileRef",p,"name","save");
        trust(methods);
        var rows=methods.path("rows");
        assertThat(rows.size()).isEqualTo(3);
        check(rows.get(0),"declaration",3,API);
        check(rows.get(1),"declaration",4,API);
        check(rows.get(2),"call",6,API);
        assertThat(rows.get(0).path("id").asText()).isEqualTo(ZERO);
        assertThat(rows.get(1).path("id").asText()).isEqualTo(INT);
        assertThat(rows.get(2).path("id").asText()).isEqualTo(ZERO);
        assertThat(rows.get(2).path("test").asBoolean(true)).isFalse();
        assertThat(rows.get(2).path("caller").asText()).endsWith("#submit()");
        status(nav("fileRef",p,"name","nothing"),"no_sites");
        status(nav("fileRef",p,"test",ID),"no_confirmed_test");
        var calls=nav("fileRef",preview(FILE),"name","save");
        trust(calls);
        assertThat(calls.path("rows").size()).isEqualTo(4);
        assertThat(calls.findValuesAsText("id")).containsExactlyInAnyOrder(ZERO,ZERO,ZERO,INT);
        assertThat(calls.toString()).doesNotContain("beta","// Api.save");
    }
    @Test void directAndMediatedRoutesAndAdviceRemainDistinct() throws Exception {
        index();
        var answer=changes("name","save","id",ZERO);
        trust(answer);
        check(answer.get("target"),"declaration",3,API);
        assertThat(answer.path("paths").size()).isEqualTo(3);
        var first=answer.at("/paths/0");
        assertThat(first.path("kind").asText()).isEqualTo("direct");
        assertThat(first.path("calls").size()).isOne();
        assertThat(first.at("/test/id").asText()).isEqualTo(ID);
        check(first.get("test"),"test",5,FILE);
        check(first.at("/calls/0"),"call",7,FILE);
        var indirect=answer.at("/paths/1");
        assertThat(indirect.path("kind").asText()).isEqualTo("mediated");
        assertThat(indirect.path("calls").size()).isEqualTo(2);
        check(indirect.get("test"),"test",12,FILE);
        check(indirect.at("/calls/0"),"call",13,FILE);
        check(indirect.at("/calls/1"),"call",6,API);
        assertThat(indirect.at("/calls/0/id")).isEqualTo(indirect.at("/calls/1/caller"));
        assertThat(indirect.at("/calls/1/id").asText()).isEqualTo(ZERO);
        assertThat(indirect.at("/calls/0/test").asBoolean()).isTrue();
        assertThat(indirect.at("/calls/1/test").asBoolean(true)).isFalse();
        assertThat(answer.at("/paths/2/test/id").asText()).isEqualTo(ID);
        check(answer.at("/paths/2/calls/0"),"call",8,FILE);
        assertThat(answer.get("paths").toString()).doesNotContain("helper","save(int)","beta");
        var leads=answer.get("suggestions");
        assertThat(leads.isArray()).isTrue();
        assertThat(leads.toString()).doesNotContain("sourceRef","sourceRole","snippet","command");
        assertThat(leads.findValuesAsText("id")).contains(ID);
        assertThat(leads.findValuesAsText("tier")).contains("call-evidence");
        var other=changes("name","save","owner","alpha.Api","signature","save(int)");
        trust(other);
        assertThat(other.path("paths").size()).isOne();
        assertThat(other.at("/paths/0/calls/0/id").asText()).isEqualTo(INT);
        check(other.at("/paths/0/calls/0"),"call",9,FILE);
    }
    @Test void changeFiltersAndNoTestProof() throws Exception {
        index();
        var page=changes("name","save");
        status(page,"ambiguous");
        assertThat(page.path("choices").size()).isEqualTo(4);
        assertThat(page.toString()).doesNotContain("sourceRef","suggestions");
        var scoped=changes("name","save","owner","alpha.Api");
        assertThat(scoped.path("choices").size()).isEqualTo(2);
        status(changes("name","save","owner","unknown"),"no_target");
        status(changes("name","save","id",ZERO,"signature","save(int)"),"no_target");
        status(changes("name","save","path",API,"line",2),"no_target");
        var exact=changes("name","save","path",API,"line",4);
        trust(exact);
        assertThat(exact.at("/target/id").asText()).isEqualTo(INT);
        var none=changes("name","untouched","owner","alpha.Api");
        status(none,"no_sites");
        assertThat(none.path("paths").isEmpty()).isTrue();
        assertThat(none.path("coverage").asText()).isEqualTo("open");
        assertThat(none.path("execution").asText()).isEqualTo("unknown");
        assertThat(none.path("suggestions").toString()).doesNotContain("sourceRef","call");
        status(changes("name","repeats","owner","alpha.ApiTest"),"unsupported_proof");
        status(changes("name","helper","owner","alpha.ApiTest"),"unsupported_proof");
        assertThat(nav("test","helper","name","save").toString()).doesNotContain("sourceRef");
    }
    @Test void recheckSelectionAcrossEditsAndIncrementalRotations() throws Exception {
        index();
        var ref=preview(FILE);
        var page=nav("fileRef",ref,"test","repeats","name","save","limit",1);
        trust(page);
        var declaration=page.at("/rows/0/sourceRef").asText();
        String token=page.path("cursor").asText();
        assertThat(token).isNotEmpty();
        String second=nav("test",ID,"name","save").at("/rows/1/sourceRef").asText();
        Files.writeString(root.resolve(FILE),"\n",StandardOpenOption.APPEND);
        refused(nav("fileRef",ref,"name","save"),"stale_reference");
        refused(call("open_source","ref",declaration),"stale_reference");
        refused(call("cite_source","ref",second,"role","call"),"stale_reference");
        refused(nav("test",ID),"evidence_unavailable");
        index();
        var updated=nav("test",ID,"name","save");
        trust(updated);
        assertThat(updated.path("generation")).isNotEqualTo(page.path("generation"));
        assertThat(updated.path("rows").size()).isEqualTo(4);
        refused(nav("fileRef",ref,"name","save"),"stale_reference");
        check(updated.at("/rows/0"),"test",5,FILE);
        var other=changes("name","save","id",ZERO);
        trust(other);
        assertThat(other.path("paths").size()).isEqualTo(3);
        var old=preview(FILE);
        McpServerMain.initializeResult(gateway,null);
        refused(nav("fileRef",old,"name","save"),"stale_reference");
    }
    @Test void operatorSubsetsAreIndependent() throws Exception {
        index();
        start(NAV);
        var page=nav("test",ID,"name","save");
        trust(page);
        assertThat(page.toString()).doesNotContain("sourceRef","sourceRole");
        assertThat(page.get("rows").size()).isEqualTo(4);
        start(CHANGE);
        var answer=changes("name","save","id",ZERO);
        trust(answer);
        assertThat(answer.toString()).doesNotContain("sourceRef","sourceRole");
        assertThat(answer.path("paths").size()).isEqualTo(3);
        start(NAV+",cite_source");
        var ref=nav("test",ID).at("/rows/0/sourceRef").asText();
        status(call("cite_source","ref",ref,"role","test"),"citation");
        start(CHANGE+",open_source");
        var other=changes("name","save","id",ZERO).at("/paths/0/test/sourceRef").asText();
        status(call("open_source","ref",other),"source");
    }
    @Test void invalidInputsCannotTriggerWideScan() {
        refused(nav(),"invalid_request");
        refused(nav("name","save"),"invalid_request");
        refused(nav("fileRef","0".repeat(32)),"invalid_request");
        refused(nav("fileRef","x","test",ID),"invalid_request");
        refused(nav("fileRef","0".repeat(32),"name","save"),"stale_reference");
        refused(nav("path",FILE,"name","save"),"invalid_request");
        refused(nav("test",ID,"owner","alpha"),"invalid_request");
        refused(nav("test",ID,"scope","tests"),"invalid_request");
        refused(changes(),"invalid_request");
        refused(changes("id",ZERO),"invalid_request");
        refused(changes("name","save","line",4),"invalid_request");
        refused(changes("name","save","path",API),"invalid_request");
        refused(changes("name","save","path","../file.java","line",4),"invalid_request");
        refused(changes("name","save","fileRef","b".repeat(32)),"invalid_request");
        refused(changes("name","save","scope","all"),"invalid_request");
        for(Object value:List.of("",23," ","\n","a".repeat(1025))) {
            refused(nav("test",value),"invalid_request");
            refused(nav("test",ID,"name",value),"invalid_request");
            refused(changes("name",value),"invalid_request");
        }
        for(Object value:List.of(0,-1,21,"5",1.5)) {
            refused(nav("test",ID,"limit",value),"invalid_request");
            refused(changes("name","save","limit",value),"invalid_request");
        }
        for(Object value:List.of(-1,1000,32769,"4",2.5)) {
            refused(nav("test",ID,"maxBytes",value),"invalid_request");
            refused(changes("name","save","maxBytes",value),"invalid_request");
        }
    }
    @Test void cursorBindingsSizesAndRestart() throws Exception {
        index();
        var first=nav("test",ID,"name","save","limit",1);
        trust(first);
        assertThat(first.path("truncated").asBoolean()).isTrue();
        String c=first.path("cursor").asText();
        assertThat(c).isNotBlank();
        var second=nav("test",ID,"name","save","limit",1,"cursor",c);
        trust(second);
        check(second.at("/rows/0"),"call",7,FILE);
        assertThat(second.get("rows").size()).isOne();
        refused(nav("test",ID,"name","save","limit",2,"cursor",c),"invalid_cursor");
        refused(nav("test",ID,"name","submit","limit",1,"cursor",c),"invalid_cursor");
        refused(nav("test",ID,"name","save","limit",1,"cursor",c+"x"),"invalid_cursor");
        refused(changes("name","save","id",ZERO,"limit",1,"cursor",c),"invalid_cursor");
        var start=changes("name","save","id",ZERO,"limit",1);
        trust(start);
        var next=start.path("cursor").asText();
        assertThat(next).isNotBlank();
        var bridge=changes("name","save","id",ZERO,"limit",1,"cursor",next);
        assertThat(bridge.at("/paths/0/kind").asText()).isEqualTo("mediated");
        var end=changes("name","save","id",ZERO,"limit",1,"cursor",bridge.path("cursor").asText());
        trust(end);
        assertThat(end.has("cursor")).isFalse();
        assertThat(end.at("/paths/0/calls/0/line").asInt()).isEqualTo(8);
        var oldRef=first.at("/rows/0/sourceRef").asText();
        Files.writeString(root.resolve(API),"\n",StandardOpenOption.APPEND);
        index();
        refused(nav("test",ID,"name","save","limit",1,"cursor",c),"invalid_cursor");
        refused(changes("name","save","id",ZERO,"limit",1,"cursor",next),"invalid_cursor");
        refused(call("open_source","ref",oldRef),"stale_reference");
    }
    @Test void refuseExcessiveFileScopeButAllowExactTest() throws Exception {
        StringBuilder body=new StringBuilder();
        for(int i=0;i<129;i++) body.append("    void method").append(i).append("() {}\n");
        write(FILE,TEST.replace("MOD","alpha").replace("class ApiTest {\n","class ApiTest {\n"+body));
        index();
        String file=preview(FILE);
        var wide=nav("fileRef",file,"name","save");
        refused(wide,"evidence_unavailable");
        assertThat(wide.path("next").asText()).containsIgnoringCase("narrow");
        var one=nav("fileRef",file,"test",ID,"name","save");
        trust(one);
        assertThat(one.path("rows").size()).isEqualTo(4);
        check(one.at("/rows/0"),"test",134,FILE);
        check(one.at("/rows/1"),"call",136,FILE);
        check(one.at("/rows/2"),"call",137,FILE);
        check(one.at("/rows/3"),"call",138,FILE);
    }
    @Test void refuseUnindexedAnswers() throws Exception {
        var file=preview(FILE);
        refused(nav("fileRef",file,"name","save"),"evidence_unavailable");
        refused(nav("test",ID),"evidence_unavailable");
        refused(changes("name","save"),"evidence_unavailable");
        assertThat(Files.exists(root.resolve(".effective-retrieval"))).isFalse();
        index();
        refused(nav("fileRef",file,"name","save"),"stale_reference");
        var exact=nav("test",ID);
        trust(exact);
        check(exact.at("/rows/0"),"test",5,FILE);
    }
    @Test void boundRepeatedMediationWorkEvenWhenNoPathIsProvable() throws Exception {
        write(FILE,TEST.replace("MOD","alpha").replace("Api.submit();","")
                .replace("void helper() { Api.save(); }",
                         "void helper() {\n"+"        Api.submit();\n".repeat(24)+"    }"));
        write(API,SOURCE.replace("MOD","alpha").replace("        save();","        save();\n".repeat(24)));
        index();
        var wide=changes("name","save","id",ZERO);
        refused(wide,"evidence_unavailable");
        assertThat(wide.path("next").asText()).containsIgnoringCase("narrow");
        var exact=changes("name","save","id",INT);
        trust(exact);
        assertThat(exact.path("paths").size()).isOne();
        check(exact.at("/paths/0/calls/0"),"call",9,FILE);
    }
    @Test void recursiveTargetDoesNotProveAnExtraPath() throws Exception {
        write(API,SOURCE.replace("MOD","alpha").replace("save() {}","save() { save(); }"));
        index();
        var answer=changes("name","save","id",ZERO);
        trust(answer);
        var paths=answer.path("paths");
        assertThat(paths.size()).isEqualTo(3);
        assertThat(paths.findValuesAsText("kind")).containsOnlyOnce("mediated");
        assertThat(paths.at("/0/test/id").asText()).isEqualTo(ID);
        check(paths.at("/0/calls/0"),"call",7,FILE);
        assertThat(paths.at("/1/test/id").asText()).endsWith("#indirect");
        assertThat(paths.at("/1/calls/1/id").asText()).isEqualTo(ZERO);
        check(paths.at("/2/calls/0"),"call",8,FILE);
    }
    @Test void sameLineNestedTestCannotPromoteOuterHelper() throws Exception {
        write(FILE,"""
            package alpha;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.Nested;
            class ApiTest {
                void run(){Api.save();} @Nested class Inner { @Test void run(){} }
            }
            """);
        index();
        var selected=nav("test","test.junit.method:alpha.ApiTest#run","name","save");
        status(selected,"no_confirmed_test");
        assertThat(selected.toString()).doesNotContain("sourceRef","Api.save");
        var answer=changes("name","save","id",ZERO);
        status(answer,"no_sites");
        assertThat(answer.path("paths").size()).isZero();
        assertThat(answer.path("unresolvedCount").asInt()).isPositive();
        assertThat(answer.path("suggestions").toString()).doesNotContain("sourceRef");
        var fileOnly=nav("fileRef",preview(FILE),"name","save");
        trust(fileOnly);
        assertThat(fileOnly.path("rows").size()).isOne();
        check(fileOnly.at("/rows/0"),"call",5,FILE);
    }
    @Test void longFileCanReachFinalPageWithoutRenewingItsPreview() throws Exception {
        write(FILE,"package alpha;\nclass ApiTest {\n void run(){\n"+"    Api.save();\n".repeat(275)+" }\n}\n");
        index();
        var file=preview(FILE);
        var page=nav("fileRef",file,"name","save","limit",16,"maxBytes",32768);
        String first=page.at("/rows/0/sourceRef").asText();
        int seen=0;
        while(true) {
            trust(page);
            assertThat(page.get("rows").size()).isBetween(1,16);
            for(var row:page.get("rows")) {
                assertThat(row.get("id").asText()).isEqualTo(ZERO);
                assertThat(row.get("line").asInt()).isEqualTo(4+seen++);
                assertThat(row.get("sourceRole").asText()).isEqualTo("call");
            }
            if (!page.path("truncated").asBoolean()) break;
            String cursor=page.path("cursor").asText();
            assertThat(cursor).isNotBlank();
            page=nav("fileRef",file,"name","save","limit",16,"maxBytes",32768,"cursor",cursor);
        }
        assertThat(seen).isEqualTo(275);
        refused(call("open_source","ref",first),"stale_reference");
        check(page.at("/rows/2"),"call",278,FILE);
        status(call("open_source","ref",file),"source");
        Files.writeString(root.resolve(FILE),"\n",StandardOpenOption.APPEND);
        refused(nav("fileRef",file,"name","save"),"stale_reference");
    }
    @Test void qualifiedAnnotationRequiredAndWrongImportIsWithheld() throws Exception {
        for(String annotation:List.of("org.junit.Test","org.junit.jupiter.api.Test","custom.Test","Test")) {
            write(FILE,"package alpha;\nimport custom.Test;\nclass ApiTest {\n @"+annotation+"\n void run(){Api.save();}\n}\n");
            index();
            var page=nav("test","run","name","save");
            if (annotation.startsWith("org.junit.")) {
                trust(page);
                check(page.at("/rows/0"),"test",5,FILE);
                check(page.at("/rows/1"),"call",5,FILE);
            } else {
                status(page,"unsupported_proof");
                assertThat(page.toString()).doesNotContain("sourceRef");
                status(changes("name","save","id",ZERO),"no_sites");
            }
        }
    }
    @Test void schemaDocumentsSuggestionLimits() throws Exception {
        try(var stream=getClass().getResourceAsStream("/mcp/agent/find_change_tests.schema.json")) {
            var schema=mapper.readTree(stream);
            assertThat(schema.at("/outputSchema/properties/suggestionsTruncated/type").asText()).isEqualTo("boolean");
        }
        index();
        var answer=changes("name","save","id",ZERO);
        assertThat(answer.path("suggestionsTruncated").isBoolean()).isTrue();
    }

    @Test void sitesVerifyNavigationAndChangeWithoutGrantAuthority() throws Exception {
        index();
        var test=nav("verification","sites","test",ID,"name","save");
        status(test,"checked_sites");
        assertThat(test.path("rows").size()).isGreaterThanOrEqualTo(3);
        assertThat(test.at("/rows/0/line").asInt()).isEqualTo(5);
        assertThat(test.at("/rows/1/line").asInt()).isEqualTo(7);
        var change=changes("verification","sites","name","save","id",ZERO);
        status(change,"checked_sites");
        assertThat(change.path("paths").size()).isEqualTo(3);
        for (var page:List.of(test,change)) {
            assertThat(page.path("verification").asText()).isEqualTo("sites");
            assertThat(page.path("resolution").asText()).isEqualTo("indexed");
            assertThat(page.path("currentComplete").asText()).isEqualTo("unknown");
            assertThat(page.path("indexedComplete").asBoolean(true)).isFalse();
            assertThat(page.toString()).doesNotContain("sourceRef","sourceRole");
        }
        refused(nav("verification","indexed","test",ID),"invalid_request");
        refused(changes("verification","indexed","name","save","id",ZERO),"invalid_request");
        var strict=changes("verification","strict","name","save","id",ZERO);
        assertThat(strict.path("verification").asText()).isEqualTo("strict");
        assertThat(strict.at("/target/sourceRef").asText()).isNotBlank();
        Files.writeString(root.resolve(FILE),"package alpha; class ApiTest {}");
        refused(nav("verification","sites","test",ID),"evidence_unavailable");
        refused(changes("verification","sites","name","save","id",ZERO),"evidence_unavailable");
    }

    @Test void selectorRoleAndModeAreBoundAndRechecked() throws Exception {
        index();
        String token=call("er_lookup","mode","file","references",true,"query",FILE,"verification","file")
                .at("/rows/0/sourceRef").asText();
        String strict=preview(FILE);
        assertThat(token).matches("[a-f0-9]{32}");
        var page=nav("verification","sites","fileRef",token,"name","save");
        status(page,"checked_sites");
        assertThat(page.path("rows").size()).isPositive();
        assertThat(page.toString()).doesNotContain("sourceRef");
        refused(nav("verification","strict","fileRef",token,"name","save"),"stale_reference");
        refused(nav("verification","sites","fileRef",strict,"name","save"),"stale_reference");
        refused(nav("verification","sites","fileRef","invalid","name","save"),"invalid_request");
        var callRef=nav("test",ID,"name","save").at("/rows/1/sourceRef").asText();
        assertThat(callRef).isNotEmpty();
        refused(nav("verification","sites","fileRef",callRef,"name","save"),"stale_reference");
        assertThat(nav("verification","sites","fileRef",token,"name","save")).isEqualTo(page);
        Files.writeString(root.resolve(FILE),"package alpha; class ApiTest {}");
        refused(nav("verification","sites","fileRef",token,"name","save"),"stale_reference");
    }

    private void matchesWitness(JsonNode extra,JsonNode path) {
        assertThat(path.path("kind").asText()).isEqualTo("direct");
        assertThat(path.get("calls").size()).isOne();
        var expected=path.at("/calls/0");
        assertThat(expected.get("test").asBoolean()).isTrue();
        var fields=List.of("path","line","column","proof","evidenceIndex","caller","id","confidence");
        assertThat(extra.size()).isEqualTo(fields.size());
        for (String field:fields) {
            assertThat(expected.hasNonNull(field)).as(field).isTrue();
            assertThat(extra.get(field)).as(field).isEqualTo(expected.get(field));
        }
        assertThat(extra.get("path")).isEqualTo(path.at("/test/path"));
        assertThat(extra.get("id").asText()).isEqualTo(ZERO);
        assertThat(extra.toString()).doesNotContain("sourceRef","sourceRole","snippet","beta");
    }

    @Test void extraInvocationIsContextOnlyAndDoesNotAdvanceTheCursor() throws Exception {
        index();
        var first=changes("name","save","id",ZERO,"limit",1);
        trust(first);
        assertThat(first.path("paths").size()).isOne();
        assertThat(first.path("truncated").asBoolean()).isTrue();
        assertThat(first.at("/paths/0/test/id").asText()).isEqualTo(ID);
        assertThat(first.at("/paths/0/otherInvocations").size()).isOne();
        var extra=first.at("/paths/0/otherInvocations/0");
        assertThat(extra.path("line").asInt()).isEqualTo(8);
        check(first.at("/paths/0/test"),"test",5,FILE);
        check(first.at("/paths/0/calls/0"),"call",7,FILE);
        var cursor=first.get("cursor").asText();
        assertThat(cursor).startsWith("1.");
        refused(changes("name","save","id",ZERO,"limit",1,"cursor","2."+cursor.substring(2)),"invalid_cursor");
        var second=changes("name","save","id",ZERO,"limit",1,"cursor",cursor);
        trust(second);
        assertThat(second.at("/paths/0/kind").asText()).isEqualTo("mediated");
        assertThat(second.toString()).doesNotContain("otherInvocations");
        assertThat(second.path("cursor").asText()).startsWith("2.");
        var third=changes("name","save","id",ZERO,"limit",1,"cursor",second.get("cursor").asText());
        trust(third);
        assertThat(third.has("cursor")).isFalse();
        assertThat(third.path("truncated").asBoolean()).isFalse();
        assertThat(third.toString()).doesNotContain("otherInvocations");
        matchesWitness(extra,third.at("/paths/0"));
        check(third.at("/paths/0/calls/0"),"call",8,FILE);
        assertThat(first.get("suggestions")).isEqualTo(third.get("suggestions"));
        assertThat(changes("name","save","id",ZERO).toString()).doesNotContain("otherInvocations");
        assertThat(nav("test",ID,"name","save","limit",1).toString()).doesNotContain("otherInvocations");
        Files.writeString(root.resolve(FILE),"\n",StandardOpenOption.APPEND);
        refused(changes("name","save","id",ZERO,"limit",1),"evidence_unavailable");
    }

    @Test void sameLineOverloadsRemainUnresolvedRatherThanAddingGuessedColumns() throws Exception {
        write(FILE,TEST.replace("MOD","alpha").replace("Api.save(1);","Api.save(); Api.save(1); Api.save();"));
        index();
        var page=changes("name","save","id",ZERO,"limit",2);
        trust(page);
        assertThat(page.path("paths").size()).isEqualTo(2);
        var extras=page.at("/paths/0/otherInvocations");
        assertThat(extras.findValuesAsText("line")).containsExactly("8");
        assertThat(page.path("unresolvedCount").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(extras.findValuesAsText("caller")).containsOnly("java.method:alpha.ApiTest#repeats()");
        assertThat(page.at("/paths/1").has("otherInvocations")).isFalse();
        var full=changes("name","save","id",ZERO,"limit",10);
        trust(full);
        assertThat(full.path("paths").size()).isEqualTo(3);
        matchesWitness(extras.get(0),full.at("/paths/2"));
        assertThat(full.toString()).doesNotContain("otherInvocations");
        var other=changes("name","save","id",INT,"limit",1);
        status(other,"no_sites");
        assertThat(other.path("unresolvedCount").asInt()).isPositive();
        assertThat(other.toString()).doesNotContain("otherInvocations");
    }

    @Test void exactResidualBudgetPreservesSuggestionsAndDropsOnlyOptionalSites() throws Exception {
        index();
        var rich=changes("name","save","id",ZERO,"limit",1,"maxBytes",32768);
        trust(rich);
        assertThat(rich.at("/paths/0/otherInvocations").size()).isOne();
        int exact=rich.toString().getBytes(UTF_8).length;
        var fit=changes("name","save","id",ZERO,"limit",1,"maxBytes",exact);
        trust(fit);
        assertThat(fit.at("/paths/0/otherInvocations")).isEqualTo(rich.at("/paths/0/otherInvocations"));
        var tight=changes("name","save","id",ZERO,"limit",1,"maxBytes",exact-1);
        trust(tight);
        assertThat(tight.path("truncated").asBoolean()).isTrue();
        assertThat(tight.path("paths").size()).isOne();
        assertThat(tight.at("/paths/0/test/id").asText()).isEqualTo(ID);
        assertThat(tight.get("suggestions")).isEqualTo(rich.get("suggestions"));
        assertThat(tight.toString()).doesNotContain("otherInvocations");
        check(tight.at("/paths/0/calls/0"),"call",7,FILE);
        check(tight.at("/paths/0/test"),"test",5,FILE);
        assertThat(tight.get("cursor").asText()).startsWith("1.");
    }

    @Test void nestedOwnersWithTheSameTestNameRemainSeparate() throws Exception {
        write(FILE,TEST.replace("MOD","alpha").replace("    void helper()", """
                    static class Inner {
                        @Test
                        void repeats() {
                            Api.save();
                            Api.save();
                        }
                    }
                    void helper()"""));
        index();
        var full=changes("name","save","id",ZERO);
        trust(full);
        var all=full.get("paths");
        assertThat(all.size()).isEqualTo(3);
        assertThat(all.at("/0/test/id").asText()).isEqualTo(ID);
        assertThat(all.at("/1/test/id").asText()).isEqualTo("test.junit.method:alpha.ApiTest#indirect");
        assertThat(all.at("/2/test/id").asText()).isEqualTo(ID);
        check(all.at("/0/calls/0"),"call",7,FILE);
        check(all.at("/2/calls/0"),"call",8,FILE);
        assertThat(all.toString()).doesNotContain(".Inner");
        assertThat(full.path("unresolvedCount").asInt()).isGreaterThanOrEqualTo(2);
        var first=changes("name","save","id",ZERO,"limit",1);
        trust(first);
        assertThat(first.path("truncated").asBoolean()).isTrue();
        assertThat(first.at("/paths/0/test/id").asText()).isEqualTo(ID);
        assertThat(first.toString()).doesNotContain(".Inner");
    }

    @Test void sameNameInSeparateTestFilesCannotMixSites() throws Exception {
        String file=FILE.replace("ApiTest","MoreTest");
        write(file,"""
                package alpha;
                import org.junit.jupiter.api.Test;
                class MoreTest {
                    @Test
                    void repeats() {
                        Api.save();
                          Api.save();
                    }
                }
                """);
        index();
        var front=changes("name","save","id",ZERO,"limit",3);
        trust(front);
        var full=changes("name","save","id",ZERO,"limit",10);
        trust(full);
        var all=full.get("paths");
        assertThat(all.size()).isEqualTo(5);
        var rows=front.get("paths");
        assertThat(rows.size()).isEqualTo(3);
        assertThat(rows.get(0).at("/test/id").asText()).isEqualTo(ID);
        assertThat(rows.get(1).at("/test/id").asText()).isEqualTo("test.junit.method:alpha.MoreTest#repeats");
        for(int i=0;i<2;i++) {
            var path=rows.get(i);
            var next=all.get(3+i);
            assertThat(path.at("/test/id")).isEqualTo(next.at("/test/id"));
            assertThat(path.get("otherInvocations").size()).isOne();
            var extra=path.at("/otherInvocations/0");
            assertThat(extra.get("caller")).isEqualTo(path.at("/calls/0/caller"));
            assertThat(extra.get("path")).isEqualTo(path.at("/test/path"));
            matchesWitness(extra,next);
        }
        assertThat(rows.get(2).path("kind").asText()).isEqualTo("mediated");
        assertThat(rows.get(2).has("otherInvocations")).isFalse();
    }

    @Test void firstOversizedSiteStopsBeforeASmallerLaterSite() throws Exception {
        write(FILE,TEST.replace("MOD","alpha").replace("        Api.save(1);",
                " ".repeat(120)+"Api.save();\nApi.save();\n        Api.save(1);"));
        index();
        var first=changes("name","save","id",ZERO,"limit",1,"maxBytes",32768);
        trust(first);
        var sites=first.at("/paths/0/otherInvocations");
        assertThat(sites.size()).isEqualTo(3);
        assertThat(sites.findValuesAsText("line")).containsExactly("8","9","10");
        assertThat(sites.get(1).toString().getBytes(UTF_8).length)
                .isGreaterThan(sites.get(2).toString().getBytes(UTF_8).length);
        var hypothetical=first.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode)hypothetical.at("/paths/0/otherInvocations")).remove(1);
        int budget=hypothetical.toString().getBytes(UTF_8).length;
        var tight=changes("name","save","id",ZERO,"limit",1,"maxBytes",budget);
        trust(tight);
        assertThat(tight.at("/paths/0/otherInvocations").size()).isOne();
        assertThat(tight.at("/paths/0/otherInvocations/0")).isEqualTo(sites.get(0));
        assertThat(tight.get("suggestions")).isEqualTo(first.get("suggestions"));
        assertThat(tight.get("cursor").asText()).startsWith("1.");
        check(tight.at("/paths/0/calls/0"),"call",7,FILE);
        check(tight.at("/paths/0/test"),"test",5,FILE);
    }
}
