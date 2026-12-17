package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class AgentCallerCatalogTest {
    @TempDir Path temp;
    static final String API="src/main/java/p/Api.java";
    static final String SRC="src/main/java/p/Pay.java";
    static final String TEST="src/test/java/p/PayTest.java";
    static final String TARGET="java.method:p.Api#pay()";
    static final String CALL="find_callers";
    static final String TEXT="find_usages";
    static final String NAMES="find_callers,find_usages,open_source,cite_source";
    Path root;
    McpToolGateway g;
    ObjectMapper mapper=new ObjectMapper();

    @BeforeEach void setup() throws Exception {
        root=temp.toRealPath();
        Files.createDirectories(root.resolve(API).getParent());
        Files.createDirectories(root.resolve(TEST).getParent());
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        Files.writeString(root.resolve(API),"""
                package p;
                public class Api {
                    @Deprecated
                    public static void pay() {}
                    public static void pay(int n) {}
                    public static void unused() {}
                }
                """);
        Files.writeString(root.resolve(SRC),"""
                package p;
                class Pay {
                    // Api.unused()
                    void start() {
                        Api.pay();
                        Api.pay();
                    }
                    void next() {
                        Api.pay(42);
                    }
                }
                """);
        Files.writeString(root.resolve(TEST),"""
                package p;
                class PayTest {
                    void check() {
                        Api.pay();
                    }
                }
                """);
        g=start(NAMES);
    }
    McpToolGateway start(String names) {
        var env=Map.of("ER_MCP_TOOLS",names,"EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        var gateway=McpServerMain.defaultGateway(env::get,System.err);
        McpServerMain.initializeResult(gateway,null);
        return gateway;
    }
    void index() throws Exception {
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        try(var files=Files.walk(root)) {
            for(Path p:files.toList()) Files.setPosixFilePermissions(p,java.nio.file.attribute.PosixFilePermissions.fromString(
                    Files.isDirectory(p)?"rwx------":"rw-------"));
        }
    }
    JsonNode call(String name,Map<String,Object> args) {
        var page=mapper.<JsonNode>valueToTree(g.invokeBounded(name,args));
        int max=(int)args.getOrDefault("maxBytes",name.equals(CALL)?8192:name.equals(TEXT)?1200:4096);
        assertThat(page.toString().getBytes(UTF_8).length).isLessThanOrEqualTo(max);
        return page;
    }
    JsonNode request(Object... fields) {
        var args=new HashMap<String,Object>();
        args.put("name","pay");
        for(int i=0;i<fields.length;i+=2) args.put((String)fields[i],fields[i+1]);
        return call(CALL,args);
    }
    void status(JsonNode page,String status) {
        assertThat(page.path("status").asText()).as(page.toString()).isEqualTo(status);
        assertThat(page.toString()).doesNotContain(root.toString(),".effective-retrieval","private notes");
    }
    void error(JsonNode page,String code) {
        status(page,"error");
        assertThat(page.path("error").asText()).isEqualTo(code);
        assertThat(page.path("next").asText()).isNotBlank();
        assertThat(page.size()).isEqualTo(3);
    }
    @Test void textBeforePublicationNeverBecomesACall() {
        var page=call(TEXT,Map.of("name","unused","sourceScope",SRC));
        status(page,"matches");
        assertThat(page.path("textOnly").asBoolean()).isTrue();
        assertThat(page.path("untrusted").asBoolean()).isTrue();
        assertThat(page.path("scope").asText()).isEqualTo("current Java text");
        assertThat(page.at("/rows/0/path").asText()).isEqualTo(SRC);
        assertThat(page.at("/rows/0/line").asInt()).isEqualTo(3);
        assertThat(page.at("/rows/0/snippet").asText()).contains("// Api.unused()");
        assertThat(page.toString()).doesNotContain("sourceRef","verified","target");
        assertThat(page.findValues("proof")).isEmpty();
        error(request("name","unused"),"evidence_unavailable");
        assertThat(Files.exists(root.resolve(".effective-retrieval"))).isFalse();
    }
    @Test void scopedLeadsResumeAndDetectDrift() throws Exception {
        g=start(TEXT);
        assertThat(g.descriptors().stream().map(t->t.name())).containsExactly(TEXT);
        var args=new HashMap<String,Object>();
        args.put("name","pay");
        args.put("sourceScope",SRC);
        args.put("limit",1);
        var first=call(TEXT,args);
        status(first,"matches");
        assertThat(first.path("truncated").asBoolean()).isTrue();
        assertThat(first.at("/rows/0/line").asInt()).isEqualTo(5);
        String token=first.path("sourceCursor").asText();
        assertThat(token).isNotBlank();
        args.put("sourceCursor",token);
        var second=call(TEXT,args);
        status(second,"matches");
        assertThat(second.at("/rows/0/line").asInt()).isEqualTo(6);
        assertThat(second.path("remaining").asInt()).isEqualTo(1);
        args.remove("sourceCursor");
        args.put("expandMatch",first.at("/rows/0/expandMatch").asText());
        var detail=call(TEXT,args);
        assertThat(detail.at("/rows/0/start").asInt()).isEqualTo(3);
        assertThat(detail.at("/rows/0/lines/2").asText()).contains("pay();");
        Files.writeString(root.resolve(SRC),"// pay()",StandardOpenOption.APPEND);
        error(call(TEXT,args),"stale_search");
        args.remove("expandMatch");
        args.put("sourceCursor",token);
        error(call(TEXT,args),"stale_search");
    }
    @Test void textSkipsUnsafeSourcesAndSignalsBudgetLoss() throws Exception {
        Files.writeString(root.resolve("Binary.java"),"BAD\0pay");
        Files.write(root.resolve("Encoding.java"),new byte[]{(byte)255});
        Files.writeString(root.resolve("Big.java"),"pay"+"x".repeat(2<<20));
        Files.createSymbolicLink(root.resolve("Alias.java"),root.resolve(SRC));
        var page=call(TEXT,Map.of("name","pay","maxBytes",8192));
        status(page,"incomplete");
        assertThat(page.path("diagnostics").toString()).contains("unsafe_entry","unsafe_text","byte_cap");
        assertThat(page.toString()).doesNotContain("Binary.java","Encoding.java","Alias.java","Big.java");
        error(call(TEXT,Map.of("name","pay","sourceScope","Alias.java")),"scope_unavailable");
        Files.writeString(root.resolve("HugeLine.java"),"pay"+"あ".repeat(800));
        var clipped=call(TEXT,Map.of("name","pay","sourceScope","HugeLine.java"));
        status(clipped,"incomplete");
        assertThat(clipped.path("skipped").asInt()).isOne();
        assertThat(clipped.path("next").asText()).contains("Oversized");
        var full=call(TEXT,Map.of("name","pay","sourceScope","HugeLine.java","maxBytes",8192));
        assertThat(full.at("/rows/0/snippet").asText()).hasSize(803);
        assertThat(full.path("textOnly").asBoolean()).isTrue();
    }
    @Test void neverAcceptCallerFiltersOrAuthorityInText() {
        for(String key:List.of("scope","id","references","owner","query","mode","intent","role","path","other"))
            error(call(TEXT,Map.of("name","pay",key,"tests")),"invalid_request");
        error(call(TEXT,Map.of()),"invalid_request");
        error(call(TEXT,Map.of("name","")),"invalid_request");
        error(call(TEXT,Map.of("name",42)),"invalid_request");
        error(call(TEXT,Map.of("name","pay","limit",21)),"invalid_request");
        error(call(TEXT,Map.of("name","pay","sourceCursor","x","expandMatch","z")),"invalid_request");
        error(call(TEXT,Map.of("name","pay","sourceScope","../outside")),"scope_unavailable");
    }
    @Test void overloadSelectionUsesAllConstraints() throws Exception {
        index();
        var page=request();
        status(page,"ambiguous");
        assertThat(page.path("choices").size()).isEqualTo(2);
        assertThat(page.has("sites")).isFalse();
        assertThat(page.has("target")).isFalse();
        assertThat(page.toString()).doesNotContain("sourceRef");
        assertThat(page.at("/choices/0/id").asText()).isEqualTo(TARGET);
        assertThat(page.at("/choices/0/path").asText()).isEqualTo(API);
        assertThat(page.at("/choices/0/line").asInt()).isEqualTo(4);
        assertThat(page.at("/choices/1/signature").asText()).isEqualTo("pay(int)");
        var selected=request("id",TARGET,"owner","Api","signature","pay()","path",API,"line",4,"maxBytes",8192);
        status(selected,"verified");
        assertThat(selected.path("sites").size()).isEqualTo(3);
        assertThat(selected.path("verifiedCount").asInt()).isEqualTo(3);
        assertThat(selected.path("truncated").asBoolean()).isFalse();
        assertThat(selected.path("scope").asText()).isEqualTo("all");
        assertThat(selected.at("/sites/0/line").asInt()).isEqualTo(5);
        assertThat(selected.at("/sites/1/line").asInt()).isEqualTo(6);
        assertThat(selected.at("/sites/2/line").asInt()).isEqualTo(4);
        status(request("id",TARGET,"signature","pay(int)"),"no_target");
        status(request("id",TARGET,"owner","other.Api"),"no_target");
        status(request("id",TARGET,"path",API,"line",3),"no_target");
        status(request("path",TEST,"line",4),"no_target");
        status(request("name","unknown"),"no_target");
        var other=request("owner","p.Api","path",API,"line",5);
        status(other,"verified");
        assertThat(other.at("/sites/0/line").asInt()).isEqualTo(9);
        assertThat(other.at("/sites/0/caller").asText()).isEqualTo("java.method:p.Pay#next()");
        assertThat(other.at("/target/signature").asText()).isEqualTo("pay(int)");
        status(request("signature","pay(int)","scope","tests"),"no_sites");
        status(request("name","unused"),"no_sites");
    }
    @Test void checkedCallCarriesDirectedIdentityAndCannotChangeRoles() throws Exception {
        index();
        var page=request("signature","pay()","scope","tests");
        status(page,"verified");
        assertThat(page.path("coverage").asText()).isEqualTo("open");
        assertThat(page.path("execution").asText()).isEqualTo("unknown");
        assertThat(page.path("dispatch").asText()).isEqualTo("unknown");
        assertThat(page.path("untrusted").asBoolean()).isTrue();
        assertThat(page.path("verifiedCount").asInt()).isOne();
        assertThat(page.path("unresolvedCount").asInt()).isZero();
        assertThat(page.path("generation").asText()).isNotBlank();
        var site=page.at("/sites/0");
        assertThat(site.path("path").asText()).isEqualTo(TEST);
        assertThat(site.path("caller").asText()).isEqualTo("java.method:p.PayTest#check()");
        assertThat(site.path("test").asBoolean()).isTrue();
        assertThat(site.path("line").asInt()).isEqualTo(4);
        assertThat(site.path("column").asInt()).isEqualTo(13);
        assertThat(site.path("snippet").asText()).isEqualTo("        Api.pay();");
        assertThat(site.path("proof").asText()).contains(":calls:"+TARGET+":L4");
        assertThat(site.path("sourceRole").asText()).isEqualTo("call");
        assertThat(page.at("/target/sourceRole").asText()).isEqualTo("declaration");
        String ref=site.path("sourceRef").asText();
        String decl=page.at("/target/sourceRef").asText();
        assertThat(ref).matches("[0-9a-f]{32}").isNotEqualTo(decl);
        var citation=cite(ref,"call");
        status(citation,"citation");
        assertThat(citation.path("line").asInt()).isEqualTo(4);
        assertThat(citation.path("column").asInt()).isEqualTo(13);
        assertThat(citation.path("id")).isEqualTo(site.path("caller"));
        assertThat(citation.path("callee").asText()).isEqualTo(TARGET);
        assertThat(citation.path("proof")).isEqualTo(site.path("proof"));
        assertThat(citation.path("snippet")).isEqualTo(site.path("snippet"));
        assertThat(citation.path("generation")).isEqualTo(page.path("generation"));
        assertThat(cite(decl,"declaration").path("snippet").asText()).contains("void pay()");
        error(cite(ref,"declaration"),"stale_reference");
        error(cite(decl,"call"),"stale_reference");
        error(cite(ref,"test"),"stale_reference");
        error(call("open_source",Map.of("ref",ref,"role","declaration")),"invalid_request");
        error(call("open_source",Map.of("ref",ref,"line",4)),"invalid_request");
        var open=call("open_source",Map.of("ref",ref,"before",0,"after",0));
        status(open,"source");
        assertThat(open.at("/lines/0")).isEqualTo(site.path("snippet"));
        assertThat(open.path("sourceRole").asText()).isEqualTo("call");
        McpServerMain.initializeResult(g,null);
        error(cite(ref,"call"),"stale_reference");
        error(cite(decl,"declaration"),"stale_reference");
    }
    JsonNode cite(String ref,String role) {
        return call("cite_source",Map.of("ref",ref,"role",role));
    }
    @Test void noHiddenDependenciesOrUnusableRefs() throws Exception {
        index();
        g=start(CALL);
        assertThat(g.descriptors().stream().map(t->t.name())).containsExactly(CALL);
        var page=request("id",TARGET,"scope","production","maxBytes",8192);
        status(page,"verified");
        assertThat(page.toString()).doesNotContain("sourceRef","sourceRole","PayTest");
        assertThat(page.path("sites").size()).isEqualTo(2);
        assertThat(page.at("/sites/0/test").asBoolean(true)).isFalse();
        assertThat(page.at("/sites/0/path").asText()).isEqualTo(SRC);
        g=start(CALL+",cite_source");
        var ref=request("id",TARGET).at("/sites/0/sourceRef").asText();
        status(cite(ref,"call"),"citation");
        g=start(CALL+",open_source");
        ref=request("id",TARGET).at("/sites/0/sourceRef").asText();
        status(call("open_source",Map.of("ref",ref)),"source");
    }
    @Test void cursorsDistinguishSelectionsAndPublications() throws Exception {
        index();
        var choices=request("limit",1);
        String choice=choices.path("cursor").asText();
        assertThat(choice).isNotBlank();
        var next=request("limit",1,"cursor",choice);
        assertThat(next.at("/choices/0/line").asInt()).isEqualTo(5);
        assertThat(next.has("cursor")).isFalse();
        error(request("limit",1,"id",TARGET,"cursor",choice),"invalid_cursor");
        var page=request("id",TARGET,"limit",1);
        String token=page.path("cursor").asText();
        assertThat(token).isNotBlank();
        assertThat(page.path("truncated").asBoolean()).isTrue();
        var second=request("id",TARGET,"limit",1,"cursor",token);
        assertThat(second.at("/sites/0/line").asInt()).isEqualTo(6);
        assertThat(request("limit",1,"id",TARGET,"cursor",token).path("cursor")).isEqualTo(second.path("cursor"));
        error(request("id",TARGET,"cursor",token),"invalid_cursor");
        error(request("id",TARGET,"limit",1,"cursor",token+"b"),"invalid_cursor");
        error(request("id",TARGET,"limit",1,"cursor",token,"scope","production"),"invalid_cursor");
        error(request("id",TARGET,"limit",1,"cursor",token,"maxBytes",2048),"invalid_cursor");
        String ref=page.at("/sites/0/sourceRef").asText();
        Files.writeString(root.resolve(SRC),"// edited",StandardOpenOption.APPEND);
        error(request("id",TARGET,"limit",1,"cursor",token),"evidence_unavailable");
        error(cite(ref,"call"),"stale_reference");
        status(call(TEXT,Map.of("name","edited")),"matches");
        index();
        error(request("id",TARGET,"limit",1,"cursor",token),"invalid_cursor");
        status(request("id",TARGET),"verified");
    }
    @Test void rejectsMalformedCallerQueriesBeforeReadingIndex() {
        for(String key:List.of("mode","sourceCursor","role","selection","intent","other","query"))
            error(request(key,"x"),"invalid_request");
        for(String key:List.of("name","owner","id","signature","cursor","scope")) {
            error(request(key,42),"invalid_request");
            error(request(key," "),"invalid_request");
            error(request(key,"ab\ncd"),"invalid_request");
            error(request(key,"a".repeat(1025)),"invalid_request");
        }
        error(request("path",API),"invalid_request");
        error(request("line",4),"invalid_request");
        error(request("path",API,"line",0),"invalid_request");
        error(request("path","../Other.java","line",4),"invalid_request");
        error(request("limit",0),"invalid_request");
        error(request("limit",51),"invalid_request");
        error(request("limit","1"),"invalid_request");
        error(request("scope","unit"),"invalid_request");
        error(request("maxBytes",32769),"invalid_request");
        error(request("maxBytes",1023),"invalid_request");
        error(call(CALL,Map.of()),"invalid_request");
    }

    @Test void unrelatedNonDisplayableInputsAreStillBytePinned() throws Exception {
        Path other=root.resolve("src/main/java/p/Other.java");
        Files.writeString(other,"package p;\nclass Other { }\n//\u202E");
        Path invalid=root.resolve("src/main/java/p/Bytes.java");
        Files.write(invalid,new byte[]{47,47,(byte)195,40,10});
        index();
        g=start(NAMES+",er_lookup");
        var page=request("signature","pay()","scope","tests");
        status(page,"verified");
        assertThat(page.path("excludedSourceTexts").asInt()).isEqualTo(2);
        assertThat(page.toString()).doesNotContain("Other.java","Bytes.java","\u202E","\ufffd");
        String callRef=page.at("/sites/0/sourceRef").asText();
        String declRef=page.at("/target/sourceRef").asText();
        status(cite(callRef,"call"),"citation");
        status(cite(declRef,"declaration"),"citation");
        var open=call("open_source",Map.of("ref",callRef));
        status(open,"source");
        assertThat(open.path("path").asText()).isEqualTo(TEST);
        assertThat(open.path("line").asInt()).isEqualTo(4);
        assertThat(open.toString()).doesNotContain("Other.java","Bytes.java","\u202E","\ufffd");
        Files.write(invalid,new byte[]{47,47,(byte)194,40,10});
        error(cite(callRef,"call"),"stale_reference");
        error(cite(declRef,"declaration"),"stale_reference");
        error(request("id",TARGET),"evidence_unavailable");
        index();
        status(request("id",TARGET),"verified");
        var strict=call("er_lookup",Map.of("mode","symbol","references",true,"query","p.Api#pay()"));
        error(strict,"tree_incomplete");
        var preview=call("er_lookup",Map.of("mode","file","references",true,"query","Other.java"));
        error(preview,"tree_incomplete");
        var fresh=request("signature","pay()","scope","tests");
        var grant=fresh.at("/sites/0/sourceRef").asText();
        Files.writeString(other,"package p;\nclass Other { }\n//\u202D");
        error(call("open_source",Map.of("ref",grant)),"stale_reference");
        error(request("signature","pay()"),"evidence_unavailable");
    }
    @Test void excludedTextCannotParticipateInSelectedProof() throws Exception {
        var path=root.resolve(TEST);
        Files.writeString(path,"//\u202E",StandardOpenOption.APPEND);
        index();
        error(request("signature","pay()","scope","tests"),"evidence_unavailable");
        error(request("signature","pay()","scope","all"),"evidence_unavailable");
        var production=request("signature","pay()","scope","production");
        status(production,"verified");
        assertThat(production.path("verifiedCount").asInt()).isEqualTo(2);
        assertThat(production.path("excludedSourceTexts").asInt()).isEqualTo(1);
        assertThat(production.toString()).doesNotContain("PayTest","\u202E");
        Files.writeString(root.resolve(API),"//\u202E",StandardOpenOption.APPEND);
        index();
        error(request("id",TARGET,"scope","production"),"evidence_unavailable");
        error(request("scope","tests"),"evidence_unavailable");
        error(request("signature","pay(int)"),"evidence_unavailable");
        error(request("path",API,"line",4),"evidence_unavailable");
    }
    @Test void failedPageDoesNotEvictGrantsAndGraphDriftRevokesThem() throws Exception {
        var file=root.resolve(SRC);
        Files.writeString(file,Files.readString(file).replace("Api.pay();","Api.pay(); //"+"x".repeat(2000)));
        index();
        var compact=request("id",TARGET,"scope","tests");
        status(compact,"verified");
        String token=compact.at("/sites/0/sourceRef").asText();
        error(request("id",TARGET,"scope","production","maxBytes",1200),"increase_max_bytes");
        status(cite(token,"call"),"citation");
        var full=request("id",TARGET,"scope","production","maxBytes",8192);
        status(full,"verified");
        assertThat(full.path("sites").size()).isEqualTo(2);
        assertThat(full.at("/sites/1/snippet").asText()).endsWith("x".repeat(2000));
        String second=full.at("/sites/1/sourceRef").asText();
        status(cite(second,"call"),"citation");
        var graph=root.resolve(".effective-retrieval/graph-snapshot.json");
        Files.writeString(graph,"\n",StandardOpenOption.APPEND);
        error(request("id",TARGET),"evidence_unavailable");
        error(cite(token,"call"),"stale_reference");
        error(cite(second,"call"),"stale_reference");
    }
    @Test void sourceSchemasDescribeSelectedControls() throws Exception {
        for(String tool:List.of(TEXT,CALL)) {
            var descriptor=g.descriptorFor(tool).orElseThrow();
            assertThat(descriptor.maxResponseSize()).isEqualTo(32768);
            try(var stream=getClass().getResourceAsStream("/mcp/agent/"+tool+".schema.json")) {
                assertThat(stream).isNotNull();
                var schema=mapper.readTree(stream);
                var input=schema.get("inputSchema");
                assertThat(input.path("additionalProperties").asBoolean(true)).isFalse();
                assertThat(input.at("/required/0").asText()).isEqualTo("name");
                assertThat(input.at("/properties/name/maxLength").asInt()).isEqualTo(1024);
                assertThat(input.at("/properties/maxBytes/minimum").asInt()).isEqualTo(1024);
                assertThat(input.at("/properties/maxBytes/maximum").asInt()).isEqualTo(32768);
                assertThat(input.at("/properties/limit/maximum").asInt()).isEqualTo(tool.equals(TEXT)?20:50);
                assertThat(input.get("properties").has("scope")).isEqualTo(tool.equals(CALL));
                assertThat(input.get("properties").has("sourceCursor")).isEqualTo(tool.equals(TEXT));
                assertThat(input.get("properties").has("signature")).isEqualTo(tool.equals(CALL));
                assertThat(schema.at("/outputSchema/required/0").asText()).isEqualTo("status");
                assertThat(schema.at("/outputSchema/properties/status/enum").toString()).contains("error");
            }
        }
    }

    @Test void callerDefaultCanFitAWholeWideSiteWithoutRaisingTextBudget() throws Exception {
        var file=root.resolve(TEST);
        Files.writeString(file,Files.readString(file).replace("Api.pay();","Api.pay(); //"+"z".repeat(4100)));
        index();
        var defaultPage=request("scope","tests","signature","pay()");
        status(defaultPage,"verified");
        int bytes=defaultPage.toString().getBytes(UTF_8).length;
        assertThat(bytes).isGreaterThan(4096).isLessThanOrEqualTo(8192);
        assertThat(defaultPage.at("/sites/0/snippet").asText()).endsWith("z".repeat(4100));
        assertThat(defaultPage.at("/sites/0/column").asInt()).isEqualTo(13);
        assertThat(defaultPage.path("truncated").asBoolean()).isFalse();
        error(request("scope","tests","signature","pay()","maxBytes",1200),"increase_max_bytes");
        error(request("scope","tests","signature","pay()","maxBytes",4096),"increase_max_bytes");
        var expanded=request("scope","tests","signature","pay()","maxBytes",8192);
        assertThat(expanded.at("/sites/0/proof")).isEqualTo(defaultPage.at("/sites/0/proof"));
        var text=call(TEXT,Map.of("name","pay","sourceScope",TEST));
        status(text,"incomplete");
        assertThat(text.path("skipped").asInt()).isEqualTo(1);
        assertThat(text.path("textOnly").asBoolean()).isTrue();
        assertThat(text.toString()).doesNotContain("sourceRef");
    }

    @Test void compilerCommentIsNotACitableCall() throws Exception {
        String escape="\\"+"u";
        String comment="        /* "+escape+"002a/ // */ Api.pay();";
        String actual="        String s=\""+escape+"003c\"; Api.pay();";
        var path=root.resolve(TEST);
        String original=Files.readString(path);
        Files.writeString(path,original.replace("        Api.pay();",comment));
        index();
        var none=request("scope","tests","signature","pay()");
        status(none,"no_sites");
        assertThat(none.path("verifiedCount").asInt()).isZero();
        assertThat(none.path("sites").isEmpty()).isTrue();
        assertThat(none.toString()).doesNotContain("PayTest","Api.pay();","\"sourceRole\":\"call\"");
        Files.writeString(path,original.replace("        Api.pay();",actual));
        index();
        var page=request("scope","tests","signature","pay()");
        status(page,"verified");
        assertThat(page.path("verifiedCount").asInt()).isOne();
        assertThat(page.at("/sites/0/column").asInt()).isEqualTo(actual.indexOf("pay")+1);
        var citation=cite(page.at("/sites/0/sourceRef").asText(),"call");
        status(citation,"citation");
        assertThat(citation.get("snippet").asText()).isEqualTo(actual);
        assertThat(citation.get("column").asInt()).isEqualTo(actual.indexOf("pay")+1);
    }

    @Test void identicalTokenLocationDoesNotProveAChangedReceiver() throws Exception {
        String escape="\\"+"u";
        String changed="/* "+escape+"002a/ Other x = new Other(); // */ Api x = new Api();";
        Path test=root.resolve(TEST);
        Files.writeString(test,"package p;\nclass PayTest {\n void check() {\n"+changed+"\n x.pay();\n }\n}\n");
        Files.writeString(test.resolveSibling("Other.java"),"package p;\nclass Other { public void pay() {} }\n");
        index();
        var page=request("scope","tests","id",TARGET);
        status(page,"no_sites");
        assertThat(page.path("sites").isEmpty()).isTrue();
        assertThat(page.path("verifiedCount").asInt()).isZero();
        assertThat(page.toString()).doesNotContain("\"sourceRole\":\"call\"","x.pay();","PayTest.java");
    }
    @Test void anonymousInitializerCannotDonateItsLinkToAnotherReceiver() throws Exception {
        Path test=root.resolve(TEST);
        var mixed=" Object o=new Object(){ { Api.pay(); } }; Other.pay();";
        Files.writeString(test,"package p;\nclass PayTest {\n void check() {\n"+mixed+"\n }\n}\n");
        Files.writeString(test.resolveSibling("Other.java"),"package p;\nclass Other { public static void pay() {} }\n");
        index();
        var page=request("scope","tests","id",TARGET);
        status(page,"no_sites");
        assertThat(page.path("verifiedCount").asInt()).isZero();
        assertThat(page.path("sites").isEmpty()).isTrue();
        assertThat(page.toString()).doesNotContain("\"sourceRole\":\"call\"","Other.pay();","PayTest.java");
    }
}
