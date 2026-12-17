package io.effective.retrieval.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class AgentReferenceCatalogTest {
    @TempDir Path temp;
    static final String NAME="src/main/java/p/A.java";
    static final String TEXT="package p;\npublic class A {\n @Deprecated\n public void pay(int x) {}\n public void pay() {}\n}\n";
    static final String ALL="er_lookup,open_source,cite_source";
    Path root,file;
    McpToolGateway g;
    ObjectMapper mapper=new ObjectMapper();

    @BeforeEach void init() throws Exception {
        root=temp.toRealPath();
        file=root.resolve(NAME);
        Files.createDirectories(file.getParent());
        Files.writeString(file,TEXT);
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        privateTree();
        g=start(ALL);
    }
    void privateTree() throws Exception {
        try(var files=Files.walk(root)) {
            for(Path p:files.toList()) Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(
                    Files.isDirectory(p)?"rwx------":"rw-------"));
        }
    }
    McpToolGateway start(String names) {
        var env=Map.of("ER_MCP_TOOLS",names,"EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        var gw=McpServerMain.defaultGateway(env::get,System.err);
        McpServerMain.initializeResult(gw,null);
        return gw;
    }
    void index() throws Exception {
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            var state=runtime.indexProject(root);
            assertThat(state.freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        privateTree();
    }
    JsonNode call(String name,Map<String,Object> args) {
        var page=mapper.<JsonNode>valueToTree(g.invokeBounded(name,args));
        assertThat(page.toString().getBytes(UTF_8).length).isLessThanOrEqualTo(4096);
        return page;
    }
    JsonNode issue(String mode,String query) {
        return call("er_lookup",Map.of("mode",mode,"query",query,"references",true));
    }
    String token(JsonNode page,String role) {
        assertThat(page.has("error")).as(page.toString()).isFalse();
        assertThat(page.get("rows").size()).isOne();
        assertThat(page.at("/rows/0/sourceRole").asText()).isEqualTo(role);
        var ref=page.at("/rows/0/sourceRef").asText();
        assertThat(ref).matches("[0-9a-f]{32}");
        return ref;
    }
    String preview() { return token(issue("file","A.java"),"preview"); }
    String proof() { return token(issue("symbol","p.A#pay(int)"),"declaration"); }
    JsonNode open(String ref) {
        return call("open_source",Map.of("ref",ref));
    }
    JsonNode cite(String ref,String role) {
        return call("cite_source",Map.of("ref",ref,"role",role));
    }
    void refused(JsonNode result,String reason) {
        assertThat(result.path("error").asText()).as(result.toString()).isEqualTo(reason);
        assertThat(result.path("status").asText()).isEqualTo("error");
        assertThat(result.path("next").asText()).isNotBlank();
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.toString()).doesNotContain("pay(int","A.java",root.toString());
    }
    void evidence(JsonNode page) {
        assertThat(page.path("coverage").asText()).isEqualTo("open");
        assertThat(page.path("execution").asText()).isEqualTo("unknown");
        assertThat(page.path("dispatch").asText()).isEqualTo("unknown");
        assertThat(page.path("untrusted").asBoolean()).isTrue();
        assertThat(page.path("static").asBoolean()).isTrue();
        assertThat(page.path("path").asText()).isEqualTo(NAME);
    }

    @Test void firstPreviewWorksBeforeIndexAndConfersNoProof() {
        var initial=issue("file","A.java");
        var ref=token(initial,"preview");
        assertThat(initial.at("/rows/0/sourceLine").asInt()).isOne();
        assertThat(initial.has("generation")).isFalse();
        var page=open(ref);
        evidence(page);
        assertThat(page.path("status").asText()).isEqualTo("source");
        assertThat(page.path("sourceRole").asText()).isEqualTo("preview");
        assertThat(page.path("line").asInt()).isOne();
        assertThat(page.path("start").asInt()).isOne();
        assertThat(page.path("end").asInt()).isEqualTo(4);
        assertThat(page.path("lines").size()).isEqualTo(4);
        assertThat(page.at("/lines/0").asText()).isEqualTo("package p;");
        assertThat(page.at("/lines/3").asText()).isEqualTo(" public void pay(int x) {}");
        assertThat(page.has("generation")).isFalse();
        assertThat(page.has("id")).isFalse();
        assertThat(page.has("declarationStart")).isFalse();
        for(String role:List.of("call","declaration","test","handler")) refused(cite(ref,role),"stale_reference");
        refused(cite(ref,"preview"),"invalid_request");
        assertThat(open(ref)).isEqualTo(page);
        var exact=call("open_source",Map.of("ref",ref,"line",5,"before",0,"after",0));
        assertThat(exact.get("lines").size()).isOne();
        assertThat(exact.at("/lines/0").asText()).isEqualTo(" public void pay() {}");
        assertThat(exact.get("start").asInt()).isEqualTo(5);
        assertThat(exact.get("end").asInt()).isEqualTo(5);
        assertThat(exact.get("line").asInt()).isEqualTo(5);
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    private JsonNode fileDeclaration() {
        return call("er_lookup",Map.of("mode","symbol","query","p.A#pay(int)",
                "references",true,"verification","file"));
    }

    @Test void singleFileAndStrictDeclarationsHaveDistinctAuthority() throws Exception {
        Path other=Files.writeString(file.resolveSibling("B.java"),"package p; class B {}\n");
        index();
        String strict=proof();
        var selected=fileDeclaration();
        var local=token(selected,"declaration");
        assertThat(selected.path("verification").asText()).isEqualTo("file");
        assertThat(selected.at("/rows/0/sourceLine").asInt()).isEqualTo(4);
        assertThat(local).isNotEqualTo(strict);
        var checked=cite(local,"declaration");
        evidence(checked);
        assertThat(checked.path("generation")).isEqualTo(selected.path("generation"));
        assertThat(checked.path("verification").asText()).isEqualTo("file");
        assertThat(checked.path("snippet").asText()).isEqualTo(" public void pay(int x) {}");
        assertThat(checked.path("declarationStart").asInt()).isEqualTo(3);
        assertThat(checked.path("line").asInt()).isEqualTo(4);
        var window=open(local);
        assertThat(window.path("verification").asText()).isEqualTo("file");
        assertThat(window.path("id").asText()).isEqualTo("java.method:p.A#pay(int)");
        refused(cite(local,"call"),"stale_reference");
        refused(call("open_source",Map.of("ref",local,"line",5)),"invalid_request");
        Files.writeString(other,"package p; class B { int unused; }\n");
        refused(open(strict),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        assertThat(cite(local,"declaration")).isEqualTo(checked);
        assertThat(open(local)).isEqualTo(window);
        var stamp=Files.getLastModifiedTime(file);
        Files.writeString(file,TEXT.replace("int x","int y"));
        Files.setLastModifiedTime(file,stamp);
        refused(cite(local,"declaration"),"stale_reference");
        refused(fileDeclaration(),"tree_incomplete");
        Files.writeString(file,TEXT);
        refused(open(local),"stale_reference");
    }

    @Test void portableCitationsRejectMetadataReplacementAndGenerationChange() throws Exception {
        index();
        var original=fileDeclaration();
        var token=token(original,"declaration");
        Path graph=root.resolve(".effective-retrieval/graph-snapshot.json");
        var saved=Files.readAllBytes(graph);
        Files.write(graph,new byte[]{32},StandardOpenOption.APPEND);
        refused(open(token),"stale_reference");
        Files.write(graph,saved);
        refused(cite(token,"declaration"),"stale_reference");
        var fresh=token(fileDeclaration(),"declaration");
        index();
        refused(open(fresh),"stale_reference");
        assertThat(fileDeclaration().path("generation")).isNotEqualTo(original.path("generation"));
        var newest=token(fileDeclaration(),"declaration");
        Files.createLink(root.resolve("linked"),file);
        refused(cite(newest,"declaration"),"stale_reference");
        refused(fileDeclaration(),"tree_incomplete");
    }

    @Test void declarationUsesPhysicalMethodNameLine() throws Exception {
        index();
        var page=issue("symbol","p.A#pay(int)");
        var ref=token(page,"declaration");
        var gen=page.path("generation").asText();
        assertThat(gen).isNotBlank();
        assertThat(page.at("/rows/0/artifactId").asText()).isEqualTo("java.method:p.A#pay(int)");
        assertThat(page.at("/rows/0/line").asInt()).isEqualTo(3);
        assertThat(page.at("/rows/0/sourceLine").asInt()).isEqualTo(4);
        var citation=cite(ref,"declaration");
        evidence(citation);
        assertThat(citation.get("status").asText()).isEqualTo("citation");
        assertThat(citation.get("generation").asText()).isEqualTo(gen);
        assertThat(citation.get("id").asText()).isEqualTo("java.method:p.A#pay(int)");
        assertThat(citation.get("snippet").asText()).isEqualTo(" public void pay(int x) {}");
        assertThat(citation.get("role").asText()).isEqualTo("declaration");
        assertThat(citation.get("line").asInt()).isEqualTo(4);
        assertThat(citation.get("declarationStart").asInt()).isEqualTo(3);
        var window=open(ref);
        evidence(window);
        assertThat(window.get("generation")).isEqualTo(citation.get("generation"));
        assertThat(window.get("id")).isEqualTo(citation.get("id"));
        assertThat(window.get("sourceRole")).isEqualTo(citation.get("role"));
        assertThat(window.get("line")).isEqualTo(citation.get("line"));
        assertThat(window.get("declarationStart")).isEqualTo(citation.get("declarationStart"));
        assertThat(window.at("/lines/3")).isEqualTo(citation.get("snippet"));
        assertThat(window.at("/lines/2").asText()).isEqualTo(" @Deprecated");
        assertThat(window.get("start").asInt()).isOne();
        assertThat(window.get("end").asInt()).isEqualTo(7);
        assertThat(window.at("/lines/6").asText("missing")).isEmpty();
        refused(call("open_source",Map.of("ref",ref,"line",4)),"invalid_request");
        refused(call("open_source",Map.of("ref",ref,"line",5)),"invalid_request");
        for(var role:List.of("call","test","handler")) refused(cite(ref,role),"stale_reference");
        assertThat(cite(ref,"declaration")).isEqualTo(citation);
        assertThat(proof()).isNotEqualTo(ref);
        refused(issue("symbol","pay"),"selection_unavailable");
        refused(issue("symbol","p.A#pay(String)"),"selection_unavailable");
        refused(issue("symbol","p.A"),"selection_unavailable");
        assertThat(call("er_lookup",Map.of("query","pay")).get("rows").size()).isEqualTo(2);
    }

    @Test void disabledConsumersCannotIssueOrDispatch() throws Exception {
        g=start("er_lookup");
        refused(issue("file","A.java"),"references_unavailable");
        refused(issue("symbol","pay"),"references_unavailable");
        assertThrows(IllegalArgumentException.class,()->open("0".repeat(32)));
        assertThrows(IllegalArgumentException.class,()->cite("0".repeat(32),"call"));
        var raw=call("er_lookup",Map.of("query","A.java"));
        assertThat(raw.at("/rows/0/path").asText()).isEqualTo(NAME);
        assertThat(raw.toString()).doesNotContain("sourceRef","sourceRole","sourceLine");
        index();
        g=start("er_lookup,cite_source");
        assertThat(g.descriptors().stream().map(t->t.name())).containsExactly("er_lookup","cite_source");
        refused(issue("file","A.java"),"references_unavailable");
        var first=proof();
        assertThat(cite(first,"declaration").path("status").asText()).isEqualTo("citation");
        assertThrows(IllegalArgumentException.class,()->open(first));
        g=start("open_source,er_lookup");
        assertThat(g.descriptors().stream().map(t->t.name())).containsExactly("open_source","er_lookup");
        refused(open(first),"stale_reference");
        var second=proof();
        assertThat(second).isNotEqualTo(first);
        assertThat(open(second).path("line").asInt()).isEqualTo(4);
        assertThrows(IllegalArgumentException.class,()->cite(second,"declaration"));
        g=start("cite_source");
        assertThat(g.descriptors()).hasSize(1);
        refused(cite(second,"declaration"),"stale_reference");
        assertThrows(IllegalArgumentException.class,this::proof);
        g=start("open_source");
        refused(open(first),"stale_reference");
        assertThrows(IllegalArgumentException.class,this::preview);
    }

    @Test void initializeRevokesSessionAndDoesNotAffectOtherGateways() {
        var old=g;
        String first=preview();
        g=start(ALL);
        String second=preview();
        assertThat(first).isNotEqualTo(second);
        refused(open(first),"stale_reference");
        assertThat(open(second).path("status").asText()).isEqualTo("source");
        McpServerMain.initializeResult(g,null);
        refused(open(second),"stale_reference");
        assertThat(preview()).isNotIn(first,second);
        g=old;
        assertThat(open(first).path("status").asText()).isEqualTo("source");
        refused(open(second),"stale_reference");
        McpServerMain.initializeResult(g,null);
        refused(open(first),"stale_reference");
    }

    @Test void strictArguments() {
        String ref=preview();
        for (String token:List.of("","123","0".repeat(33),"F".repeat(32),"x".repeat(32),ref+"\n")) {
            refused(open(token),"invalid_request");
            refused(cite(token,"call"),"invalid_request");
        }
        refused(open("0".repeat(32)),"stale_reference");
        refused(call("open_source",Map.of()),"invalid_request");
        refused(call("open_source",Map.of("ref",ref,"path","A.java")),"invalid_request");
        refused(call("open_source",Map.of("ref",ref,"role","call")),"invalid_request");
        refused(call("cite_source",Map.of("ref",ref,"role","test","line",1)),"invalid_request");
        refused(call("cite_source",Map.of("ref",ref)),"invalid_request");
        refused(call("cite_source",Map.of("role","call")),"invalid_request");
        refused(cite(ref,"Test"),"invalid_request");
        for (Object n:List.of(-1,13,1.5,true,"5",4294967297L)) {
            refused(call("open_source",Map.of("ref",ref,"before",n)),"invalid_request");
            refused(call("open_source",Map.of("ref",ref,"after",n)),"invalid_request");
        }
        for (Object n:List.of(-1,0,8,2.5,"2",false,4294967297L))
            refused(call("open_source",Map.of("ref",ref,"line",n)),"invalid_request");
        for (String mode:List.of("description","literal","auto","invalid"))
            refused(issue(mode,"A.java"),"invalid_request");
        for (Object n:List.of(true,0,1023,4097,"4096",1.2))
            refused(call("er_lookup",Map.of("references",true,"query","A.java","mode","file","maxBytes",n)),"invalid_request");
        for (Object n:List.of(false,"true",1))
            refused(call("er_lookup",Map.of("references",n,"query","A.java","mode","file")),"invalid_request");
        refused(call("er_lookup",Map.of("references",true,"query","A.java")),"invalid_request");
        refused(call("er_lookup",Map.of("references",true,"query","A.java","mode","file","limit",1)),"invalid_request");
        assertThat(open(ref).get("lines").size()).isEqualTo(4);
        assertThat(open(ref).at("/lines/1").asText()).isEqualTo("public class A {");
    }

    @Test void unrelatedEditsRevokeThePublishedInventoryButNeverUpgradePreview() throws Exception {
        Path other=Files.writeString(file.resolveSibling("B.java"),"package p; class B {}\n");
        index();
        var token=proof();
        var old=Files.readString(other);
        var time=Files.getLastModifiedTime(other);
        var preview=preview();
        assertThat(open(token).path("line").asInt()).isEqualTo(4);
        assertThat(cite(token,"declaration").path("status").asText()).isEqualTo("citation");
        Files.writeString(other,old.replace("B","C"));
        Files.setLastModifiedTime(other,time);
        assertThat(Files.size(other)).isEqualTo(old.length());
        assertThat(Files.getLastModifiedTime(other)).isEqualTo(time);
        refused(open(token),"stale_reference");
        refused(cite(token,"declaration"),"stale_reference");
        assertThat(open(preview).get("sourceRole").asText()).isEqualTo("preview");
        refused(cite(preview,"declaration"),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        Files.writeString(other,old);
        refused(open(token),"stale_reference");
        var fresh=proof();
        assertThat(fresh).isNotEqualTo(token);
        assertThat(open(fresh).get("lines").size()).isEqualTo(7);
        Files.delete(other);
        refused(cite(fresh,"declaration"),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
    }

    @Test void restoredMetadataFilesCannotReauthorizeAnOldCitation() throws Exception {
        index();
        Path workspace=root.resolve(".effective-retrieval");
        for(var name:List.of("index-manifest.json","index-publication.json","fact-cache.json.gz","graph-snapshot.json")) {
            var handle=proof();
            var citation=cite(handle,"declaration");
            assertThat(citation.get("status").asText()).isEqualTo("citation");
            Path input=workspace.resolve(name);
            FileTime mtime=Files.getLastModifiedTime(input);
            byte[] contents=Files.readAllBytes(input);
            Path original=Files.move(input,workspace.resolve("original"));
            Files.write(input,contents);
            Files.setPosixFilePermissions(input,PosixFilePermissions.fromString("rw-------"));
            Files.setLastModifiedTime(input,mtime);
            assertThat(Files.getLastModifiedTime(input)).isEqualTo(mtime);
            assertThat(Files.readAllBytes(input)).isEqualTo(contents);
            assertThat(Files.isSameFile(original,input)).isFalse();
            refused(cite(handle,"declaration"),"stale_reference");
            refused(open(handle),"stale_reference");
            Files.delete(input);
            Files.move(original,input);
            refused(cite(handle,"declaration"),"stale_reference");
            var next=proof();
            assertThat(next).isNotEqualTo(handle);
            assertThat(cite(next,"declaration")).isEqualTo(citation);
        }
    }

    @Test void metadataLinksAndMissingCacheCannotProduceAReference() throws Exception {
        index();
        var token=proof();
        var input=root.resolve(".effective-retrieval/fact-cache.json.gz");
        var moved=Files.move(input,input.resolveSibling("away"));
        refused(open(token),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        Files.createSymbolicLink(input,moved);
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        Files.delete(input);
        Files.createLink(input,moved);
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        Files.delete(input);
        Files.move(moved,input);
        var fresh=proof();
        assertThat(cite(fresh,"declaration").get("status").asText()).isEqualTo("citation");
        Files.setPosixFilePermissions(input,PosixFilePermissions.fromString("rw-rw----"));
        refused(cite(fresh,"declaration"),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        var preview=preview();
        assertThat(open(preview).path("status").asText()).isEqualTo("source");
        refused(cite(preview,"call"),"stale_reference");
    }

    @Test void newGenerationCannotRedirectCitationOrReturnChangedLine() throws Exception {
        index();
        var old=proof();
        var previous=cite(old,"declaration");
        var selector=preview();
        Files.writeString(file,TEXT.replace("int x","int y"));
        refused(open(selector),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        index();
        refused(cite(old,"declaration"),"stale_reference");
        refused(open(old),"stale_reference");
        var fresh=proof();
        assertThat(fresh).isNotEqualTo(old);
        var current=cite(fresh,"declaration");
        evidence(current);
        assertThat(current.path("generation").asText()).isNotBlank();
        assertThat(current.get("generation")).isNotEqualTo(previous.get("generation"));
        assertThat(current.get("id")).isEqualTo(previous.get("id"));
        assertThat(current.get("line")).isEqualTo(previous.get("line"));
        assertThat(current.get("snippet").asText()).isEqualTo(" public void pay(int y) {}");
        assertThat(current.toString()).doesNotContain("int x");
    }

    @Test void incompleteOrInvalidSourceCannotBeUsedForAnyVerifiedRole() throws Exception {
        index();
        var token=proof();
        var other=Files.writeString(file.resolveSibling("Unindexed.java"),"class Unindexed {}");
        refused(cite(token,"declaration"),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        Files.delete(other);
        var current=proof();
        Files.write(file,new byte[]{(byte)0xff});
        refused(open(current),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        refused(issue("file","A.java"),"tree_incomplete");
        Files.writeString(file,TEXT);
        refused(open(current),"stale_reference");
        var fresh=proof();
        assertThat(cite(fresh,"declaration").get("line").asInt()).isEqualTo(4);
        Files.writeString(file,TEXT.replace("int x","int \u202ex"));
        refused(cite(fresh,"declaration"),"stale_reference");
        refused(issue("file","A.java"),"tree_incomplete");
    }

    @Test void noTruncatedCodeOrCredentialsWhenCheckedLineIsTooLong() throws Exception {
        var source=TEXT.replace("pay(int x) {}","pay(int x) { /*"+"雪".repeat(1800)+"*/ }");
        Files.writeString(file,source);
        index();
        var ref=proof();
        refused(cite(ref,"declaration"),"response_limit");
        refused(open(ref),"response_limit");
        refused(call("open_source",Map.of("before",0,"after",0,"ref",ref)),"response_limit");
        var preview=preview();
        var one=call("open_source",Map.of("line",5,"before",0,"after",0,"ref",preview));
        assertThat(one.at("/lines/0").asText()).isEqualTo(" public void pay() {}");
        assertThat(one.toString()).doesNotContain("雪");
        refused(call("open_source",Map.of("line",5,"before",1,"after",0,"ref",preview)),"response_limit");
        refused(cite(preview,"declaration"),"stale_reference");
        var proof2=token(issue("symbol","p.A#pay()"),"declaration");
        var second=cite(proof2,"declaration");
        assertThat(second.get("snippet").asText()).isEqualTo(" public void pay() {}");
        assertThat(second.get("line").asInt()).isEqualTo(5);
        assertThat(second.get("declarationStart").asInt()).isEqualTo(5);
        refused(open(proof2),"response_limit");
        var direct=call("open_source",Map.of("before",0,"after",0,"ref",proof2));
        assertThat(direct.at("/lines/0")).isEqualTo(second.get("snippet"));
        assertThat(direct.get("end").asInt()).isEqualTo(5);
        assertThat(direct.get("start").asInt()).isEqualTo(5);
    }

    @Test void refusalOnUnrelatedSelectionCannotRevokePreview() throws Exception {
        Files.writeString(file.resolveSibling("Empty.java"),"");
        privateTree();
        var first=preview();
        var window=open(first);
        evidence(window);
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        assertThat(open(first)).isEqualTo(window);
        refused(issue("file","Empty.java"),"tree_incomplete");
        assertThat(open(first)).isEqualTo(window);
        refused(issue("file","Missing.java"),"selection_unavailable");
        assertThat(open(first)).isEqualTo(window);
        refused(issue("literal","A.java"),"invalid_request");
        assertThat(open(first)).isEqualTo(window);
        Files.writeString(file,TEXT+"// drift\n");
        refused(open(first),"stale_reference");
    }

    @Test void suffixSearchCannotMintAQualifiedPathReference() {
        var suffix="java/p/A.java";
        var normal=call("er_lookup",Map.of("query",suffix,"mode","file","fileMatch","exact"));
        assertThat(normal.get("observed").asInt()).isOne();
        assertThat(normal.at("/rows/0/path").asText()).isEqualTo(NAME);
        assertThat(normal.toString()).doesNotContain("sourceRef");
        refused(issue("file",suffix),"selection_unavailable");
        refused(issue("file","p/A.java"),"selection_unavailable");
        var full=token(issue("file",NAME),"preview");
        assertThat(open(full).path("path").asText()).isEqualTo(NAME);
        var base=preview();
        assertThat(open(base)).isEqualTo(open(full));
        assertThat(call("er_lookup",Map.of("query",suffix,"mode","file","fileMatch","exact"))).isEqualTo(normal);
    }

    @Test void publishedAnswerFieldsMatchSpecificSchemas() throws Exception {
        index();
        var declaration=proof();
        for (String name:List.of("open_source","cite_source")) {
            try(var stream=getClass().getResourceAsStream("/mcp/agent/"+name+".schema.json")) {
                var schema=mapper.readTree(stream).get("outputSchema");
                var fields=schema.get("properties");
                boolean open=name.equals("open_source");
                var answer=open ? open(declaration) : cite(declaration,"declaration");
                evidence(answer);
                answer.fieldNames().forEachRemaining(k->assertThat(fields.has(k)).as(k).isTrue());
                assertThat(fields.has("next")).isTrue();
                assertThat(fields.has("error")).isTrue();
                assertThat(fields.has("role")).isEqualTo(!open);
                assertThat(fields.has("snippet")).isEqualTo(!open);
                assertThat(fields.has("sourceRole")).isEqualTo(open);
                assertThat(fields.has("lines")).isEqualTo(open);
                assertThat(fields.has("start")).isEqualTo(open);
                assertThat(fields.has("end")).isEqualTo(open);
                assertThat(fields.at("/declarationStart/type").asText()).isEqualTo("integer");
                assertThat(fields.at("/static/type").asText()).isEqualTo("boolean");
                assertThat(fields.at("/untrusted/type").asText()).isEqualTo("boolean");
            }
        }
    }
    String statementSource(String body) {
        return TEXT.replace("pay(int x) {}","pay(int x) {\n"+body+"\n }");
    }
    JsonNode hint(String ref,String question) {
        return call("open_source",Map.of("ref",ref,"statementQuery",question));
    }
    @Test void anchoredStatementPreservesSourceAndCitation() throws Exception {
        var body="  if(x>0) {\n   service\n    .save(image);\n  }";
        var text=statementSource(body).replace("\n","\r\n");
        Files.writeString(file,text);
        index();
        var ref=proof();
        var plain=open(ref);
        var before=cite(ref,"declaration");
        var answer=hint(ref,"Where do we store the image?");
        assertThat(answer.path("statementStatus").asText()).as(answer.toString()).isEqualTo("candidate");
        assertThat(answer.get("status").asText()).isEqualTo("source");
        assertThat(answer.get("sourceRole").asText()).isEqualTo("declaration");
        assertThat(answer.get("line").asInt()).isEqualTo(4);
        assertThat(answer.get("declarationStart").asInt()).isEqualTo(3);
        assertThat(answer.get("path").asText()).isEqualTo(NAME);
        assertThat(answer.get("lines")).isEqualTo(plain.get("lines"));
        assertThat(answer.get("generation")).isEqualTo(plain.get("generation"));
        assertThat(answer.get("id")).isEqualTo(plain.get("id"));
        assertThat(answer.get("start")).isEqualTo(plain.get("start"));
        assertThat(answer.get("end")).isEqualTo(plain.get("end"));
        var statement=answer.get("statement");
        assertThat(statement.get("line").asInt()).isEqualTo(7);
        assertThat(statement.get("column").asInt()).isEqualTo(6);
        assertThat(statement.get("start").asInt()).isEqualTo(6);
        assertThat(statement.get("end").asInt()).isEqualTo(7);
        assertThat(statement.get("name").asText()).isEqualTo("save");
        assertThat(statement.get("lines").size()).isEqualTo(2);
        assertThat(statement.at("/lines/0").asText()).isEqualTo("   service");
        assertThat(statement.at("/lines/1").asText()).isEqualTo("    .save(image);");
        assertThat(statement.get("controls").size()).isEqualTo(1);
        assertThat(statement.at("/controls/0/kind").asText()).isEqualTo("then");
        assertThat(statement.at("/controls/0/line").asInt()).isEqualTo(5);
        assertThat(statement.get("confidence").asText()).isEqualTo("HEURISTIC");
        assertThat(statement.get("untrusted").asBoolean()).isTrue();
        assertThat(statement.has("sourceRef")).isFalse();
        assertThat(statement.has("role")).isFalse();
        assertThat(cite(ref,"declaration")).isEqualTo(before);
        assertThat(before.path("line").asInt()).isEqualTo(4);
        assertThat(before.path("role").asText()).isEqualTo("declaration");
        assertThat(open(ref)).isEqualTo(plain);
        assertThat(hint(ref,"Where do we store the image?")).isEqualTo(answer);
        assertThat(hint(ref,"delete image").get("statementStatus").asText()).isEqualTo("withheld");
        assertThat(hint(ref,"delete image").has("statement")).isFalse();
        assertThat(hint(ref,"delete image").get("lines")).isEqualTo(plain.get("lines"));
        refused(call("cite_source",Map.of("ref",ref,"role","declaration","statementQuery","save image")),"invalid_request");
        refused(call("open_source",Map.of("ref",ref,"line",7,"statementQuery","save image")),"invalid_request");
        refused(call("open_source",Map.of("ref",ref,"statementQuery","save\nimage")),"invalid_request");
        refused(hint(preview(),"save image"),"invalid_request");
        assertThat(open(ref)).isEqualTo(plain);
    }
    @Test void windowOutsideDefaultRangeDoesNotExpandOrdinaryContext() throws Exception {
        Files.writeString(file,statementSource("\n".repeat(20)+"  documents.remove(document);"));
        index();
        String token=proof();
        var plain=open(token);
        var answer=hint(token,"discard document");
        assertThat(answer.get("statementStatus").asText()).isEqualTo("candidate");
        assertThat(answer.at("/statement/line").asInt()).isEqualTo(25);
        assertThat(answer.at("/statement/lines/0").asText()).isEqualTo("  documents.remove(document);");
        assertThat(answer.get("lines")).isEqualTo(plain.get("lines"));
        assertThat(plain.has("statementStatus")).isFalse();
        assertThat(plain.get("end").asInt()).isLessThan(25);
        assertThat(answer.get("end")).isEqualTo(plain.get("end"));
        var narrow=call("open_source",Map.of("ref",token,"before",0,"after",0,"statementQuery","discard document"));
        assertThat(narrow.get("lines").size()).isEqualTo(1);
        assertThat(narrow.get("statement")).isEqualTo(answer.get("statement"));
        assertThat(cite(token,"declaration").get("line").asInt()).isEqualTo(4);
        Files.writeString(file,TEXT);
        refused(hint(token,"discard document"),"stale_reference");
        refused(open(token),"stale_reference");
        refused(cite(token,"declaration"),"stale_reference");
    }
    @Test void unsupportedInputStillAllowsOrdinarySource() throws Exception {
        Files.writeString(file,statementSource("  // "+'\\'+"u0041\n  cache.save(image);"));
        index();
        String token=proof();
        var plain=open(token);
        var answer=hint(token,"save image");
        assertThat(answer.get("statementStatus").asText()).isEqualTo("unsupported");
        assertThat(answer.has("statement")).isFalse();
        assertThat(answer.get("lines")).isEqualTo(plain.get("lines"));
        assertThat(answer.get("start")).isEqualTo(plain.get("start"));
        assertThat(answer.get("end")).isEqualTo(plain.get("end"));
        assertThat(answer.get("id")).isEqualTo(plain.get("id"));
        assertThat(answer.get("sourceRole")).isEqualTo(plain.get("sourceRole"));
        assertThat(answer.get("generation")).isEqualTo(plain.get("generation"));
        assertThat(plain.has("statement")).isFalse();
        assertThat(plain.has("statementStatus")).isFalse();
        assertThat(cite(token,"declaration").get("line").asInt()).isEqualTo(4);
        assertThat(open(token)).isEqualTo(plain);
    }
    @Test void failedFileSelectionCannotEvictIndependentStrictDeclaration() throws Exception {
        var edge=Files.createDirectory(file.getParent().resolveSibling("edge."));
        Files.writeString(edge.resolve("B.java"),"package p; public class B { public void other() {} }\n");
        index();
        var strict=proof();
        var before=cite(strict,"declaration");
        evidence(before);
        var refused=call("er_lookup",Map.of("mode","symbol","query","p.B#other()",
                "references",true,"verification","file"));
        refused(refused,"tree_incomplete");
        assertThat(cite(strict,"declaration")).isEqualTo(before);
    }

    @Test void symlinkedPublicationCannotSupportFileProof() throws Exception {
        index();
        var checked=token(fileDeclaration(),"declaration");
        var dir=root.resolve(".effective-retrieval");
        var moved=Files.move(dir,root.resolve(".moved"));
        Files.createSymbolicLink(dir,moved);
        refused(cite(checked,"declaration"),"stale_reference");
        refused(fileDeclaration(),"selection_unavailable");
        Files.delete(dir);
        Files.move(moved,dir);
        refused(open(checked),"stale_reference");
    }

    @Test void sizeLimitIsBeforePhysicalLineNormalization() throws Exception {
        String text=statementSource("  cache.save(image);").replace("\n","\r\n")+"//";
        String fill=("x".repeat(510)+"\r\n//").repeat(1024);
        String large=text+fill.substring(0,524289-text.length());
        assertThat(large.length()).isEqualTo(524289);
        assertThat(large.replace("\r\n","\n").length()).isLessThan(524288);
        Files.writeString(file,large);
        Files.writeString(root.resolve("retrieval-profile.yml"),"pluginSettings:\n  java-parse:\n    parseMaxFileBytes: 600000\n");
        privateTree();
        index();
        String local=token(fileDeclaration(),"declaration");
        var window=open(local);
        assertThat(window.path("status").asText()).isEqualTo("source");
        assertThat(window.path("verification").asText()).isEqualTo("file");
        var portable=hint(local,"save image");
        assertThat(portable.path("statementStatus").asText()).isEqualTo("unsupported");
        assertThat(portable.has("statement")).isFalse();
        assertThat(portable.path("lines")).isEqualTo(window.path("lines"));
        String token=proof();
        var plain=open(token);
        assertThat(plain.get("status").asText()).isEqualTo("source");
        var answer=hint(token,"save image");
        assertThat(answer.get("statementStatus").asText()).isEqualTo("unsupported");
        assertThat(answer.has("statement")).isFalse();
        assertThat(answer.get("lines")).isEqualTo(plain.get("lines"));
        assertThat(answer.get("id")).isEqualTo(plain.get("id"));
        assertThat(answer.get("generation")).isEqualTo(plain.get("generation"));
        assertThat(open(token)).isEqualTo(plain);
    }

    @Test void inlineExactSourceMatchesSeparateReadsAndCitations() throws Exception {
        index();
        for(String verification:List.of("strict","file")) {
            for(String mode:List.of("file","symbol")) {
                boolean preview=mode.equals("file");
                String role=preview?"preview":"declaration";
                var args=new HashMap<String,Object>(Map.of("mode",mode,"inline",true,"verification",verification,
                        "query",preview?NAME:"p.A#pay(int)"));
                var page=call("er_lookup",args);
                var row=page.at("/rows/0");
                var source=row.get("source");
                assertThat(page.toString()).doesNotContain("sourceRef");
                evidence(source);
                assertThat(source.path("line").asInt()).isEqualTo(preview?1:4);
                assertThat(source.path("sourceRole").asText()).isEqualTo(role);
                assertThat(row.has("citation")).isEqualTo(!preview);
                args.put("references",true);
                var with=call("er_lookup",args);
                String ref=token(with,role);
                assertThat(with.at("/rows/0/source")).isEqualTo(source);
                assertThat(open(ref)).isEqualTo(source);
                if(!preview) {
                    var proof=with.at("/rows/0/citation");
                    evidence(proof);
                    assertThat(proof).isEqualTo(row.get("citation")).isEqualTo(cite(ref,role));
                    assertThat(proof.path("role").asText()).isEqualTo("declaration");
                    assertThat(proof.path("snippet").asText()).isEqualTo(" public void pay(int x) {}");
                    assertThat(proof.path("declarationStart").asInt()).isEqualTo(3);
                    refused(cite(ref,"call"),"stale_reference");
                } else refused(cite(ref,"declaration"),"stale_reference");
                args.remove("inline");
                var ordinary=call("er_lookup",args);
                assertThat(ordinary.at("/rows/0").has("source")).isFalse();
                assertThat(open(token(ordinary,role))).isEqualTo(source);
            }
        }
    }

    @Test void inlineLookupChecksSelectionConsumerAndRevision() throws Exception {
        var preview=Map.<String,Object>of("mode","file","query",NAME,"inline",true);
        var select=Map.<String,Object>of("mode","symbol","query","p.A#pay(int)","inline",true);
        for(String tools:List.of("er_lookup","er_lookup,cite_source","er_lookup,open_source")) {
            g=start(tools);
            refused(call("er_lookup",select),"references_unavailable");
            if(tools.contains("open_source")) evidence(call("er_lookup",preview).at("/rows/0/source"));
            else refused(call("er_lookup",preview),"references_unavailable");
        }
        g=start(ALL);
        index();
        for(String name:List.of("pay","p.A","p.A#pay(String)"))
            refused(call("er_lookup",Map.of("mode","symbol","query",name,"inline",true)),"selection_unavailable");
        refused(call("er_lookup",Map.of("mode","file","query","missing.java","inline",true)),"selection_unavailable");
        for(String mode:List.of("description","literal","auto","semantic"))
            refused(call("er_lookup",Map.of("mode",mode,"query","pay","inline",true)),"invalid_request");
        Files.writeString(file,TEXT.replace("pay","bad"));
        refused(call("er_lookup",select),"tree_incomplete");
        refused(call("er_lookup",Map.of("mode","symbol","query","p.A#pay(int)","verification","file","inline",true)),
                "tree_incomplete");
    }

    @Test void checkedPairsRefuseChangesInsideDeclarationCallback() throws Exception {
        index();
        var factory=RetrievalRuntimeFactory.localDefault();
        var env=Map.of("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        var facade=McpServerMain.defaultFacade(env::get,System.err,factory);
        var project=AgentCatalog.session(root.toString(),factory,List.of(ALL.split(",")),facade::bindAgent);
        var lookup=new io.effective.retrieval.core.runtime.service.AgentLookup(project,facade::resolveSymbol,null);
        for(String scope:List.of("file","strict")) {
            for(String name:List.of("index-manifest.json","index-publication.json","graph-snapshot.json","fact-cache.json.gz")) {
                Path p=root.resolve(".effective-retrieval").resolve(name);
                var contents=Files.readAllBytes(p);
                var stamp=Files.getLastModifiedTime(p);
                var calls=new java.util.concurrent.atomic.AtomicInteger();
                var reader=new io.effective.retrieval.core.runtime.service.AgentReferences(lookup,(id,text,line)->{
                    var actual=factory.declarationLine(id,text,line);
                    assertThat(actual).isEqualTo(4);
                    calls.incrementAndGet();
                    try {
                        byte[] changed=contents.clone();
                        changed[changed.length/2]^=1;
                        Files.write(p,changed);
                        Files.setLastModifiedTime(p,stamp);
                    } catch(java.io.IOException ex) { throw new AssertionError(ex); }
                    return actual;
                },true,true,System::nanoTime);
                try {
                    var result=reader.lookup(Map.of("inline",true,"references",true,"mode","symbol",
                            "query","p.A#pay(int)","verification",scope));
                    assertThat(calls.get()).as(name+scope).isOne();
                    assertThat(result).containsEntry("error","tree_incomplete").containsOnlyKeys("status","error","next");
                    assertThat(Files.size(p)).isEqualTo(contents.length);
                    assertThat(Files.getLastModifiedTime(p)).isEqualTo(stamp);
                } finally {
                    Files.write(p,contents);
                    Files.setLastModifiedTime(p,stamp);
                    facade.releaseCallScopedBinding();
                }
            }
        }
    }

    @Test void replacementAndRecoveryRequireNewFileAndStrictGrants() throws Exception {
        index();
        var workspace=root.resolve(".effective-retrieval");
        for (String name:List.of("index-manifest.json","index-publication.json","graph-snapshot.json","fact-cache.json.gz")) {
            String scoped=token(fileDeclaration(),"declaration");
            String strict=proof();
            var metadata=workspace.resolve(name);
            var stamp=Files.getLastModifiedTime(metadata);
            var staged=Files.copy(metadata,workspace.resolve("copy"),StandardCopyOption.COPY_ATTRIBUTES);
            Files.move(staged,metadata,StandardCopyOption.REPLACE_EXISTING);
            Files.setLastModifiedTime(metadata,stamp);
            refused(open(scoped),"stale_reference");
            refused(cite(strict,"declaration"),"stale_reference");
            evidence(open(token(fileDeclaration(),"declaration")));
            evidence(cite(proof(),"declaration"));
        }
        Path receipt=workspace.resolve("index-publication.json");
        var first=Files.readAllBytes(receipt);
        String old=token(fileDeclaration(),"declaration");
        Files.writeString(file,TEXT+"\n");
        index();
        var second=Files.readAllBytes(receipt);
        assertThat(second).isNotEqualTo(first);
        refused(open(old),"stale_reference");
        for(byte[] invalid:List.of(first,new byte[]{'{'})) {
            String local=token(fileDeclaration(),"declaration");
            String strict=proof();
            Files.write(receipt,invalid);
            refused(open(local),"stale_reference");
            refused(cite(strict,"declaration"),"stale_reference");
            refused(fileDeclaration(),"selection_unavailable");
            Files.write(receipt,second);
            refused(cite(local,"declaration"),"stale_reference");
            evidence(open(proof()));
        }
        var cache=workspace.resolve("fact-cache.json.gz");
        var held=Files.move(cache,workspace.resolve("held"));
        refused(fileDeclaration(),"selection_unavailable");
        Files.move(held,cache);
        evidence(cite(token(fileDeclaration(),"declaration"),"declaration"));
    }

    @Test void unreadableUnrelatedInputNeverSilentlyDowngrades() throws Exception {
        var other=Files.writeString(file.resolveSibling("Other.java"),"package p; class Other {}");
        index();
        var strict=proof();
        var modes=Map.<String,Object>of("query","p.A#pay(int)","mode","symbol","inline",true);
        var original=Files.getPosixFilePermissions(other);
        try {
            Files.setPosixFilePermissions(other,PosixFilePermissions.fromString("---------"));
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(other),"process bypasses file permissions");
            org.junit.jupiter.api.Assertions.assertThrows(java.nio.file.AccessDeniedException.class,
                    () -> Files.readAllBytes(other));
            refused(open(strict),"stale_reference");
            refused(cite(strict,"declaration"),"stale_reference");
            refused(call("er_lookup",modes),"tree_incomplete");
            evidence(cite(token(fileDeclaration(),"declaration"),"declaration"));
        } finally {
            Files.setPosixFilePermissions(other,original);
        }
        evidence(call("er_lookup",modes).at("/rows/0/citation"));
    }

    @Test void groupWritableUnrelatedInputNeverSilentlyDowngrades() throws Exception {
        var other=Files.writeString(file.resolveSibling("Other.java"),"package p; class Other {}");
        index();
        var token=proof();
        var modes=Map.<String,Object>of("query","p.A#pay(int)","mode","symbol","inline",true);
        Files.setPosixFilePermissions(other,PosixFilePermissions.fromString("rw-rw----"));
        refused(open(token),"stale_reference");
        refused(call("er_lookup",modes),"tree_incomplete");
        evidence(cite(token(fileDeclaration(),"declaration"),"declaration"));
        Files.setPosixFilePermissions(other,PosixFilePermissions.fromString("rw-------"));
        evidence(call("er_lookup",modes).at("/rows/0/citation"));
        Files.write(file,new byte[]{-1,-2});
        refused(call("er_lookup",modes),"tree_incomplete");
        refused(fileDeclaration(),"tree_incomplete");
    }

    @Test void savedBatchAndMembershipChangesRefusePriorCitationsBeforeRefresh() throws Exception {
        var other=Files.writeString(file.resolveSibling("Other.java"),"package p; class Other { int v=0; }");
        index();
        String local=token(fileDeclaration(),"declaration");
        var old=proof();
        var sibling=proof();
        var time=Files.getLastModifiedTime(other);
        for(int i=1;i<=8;i++) {
            Files.writeString(other,"package p; class Other { int v="+i+"; }");
            Files.setLastModifiedTime(other,time);
        }
        refused(cite(old,"declaration"),"stale_reference");
        evidence(cite(local,"declaration"));
        Files.writeString(other,"package p; class Other { int v=0; }");
        Files.setLastModifiedTime(other,time);
        refused(open(sibling),"stale_reference");
        evidence(cite(proof(),"declaration"));
        var renamed=file.resolveSibling("Renamed.java");
        var prior=proof();
        Files.move(other,renamed);
        refused(cite(prior,"declaration"),"stale_reference");
        refused(issue("symbol","p.A#pay(int)"),"tree_incomplete");
        index();
        prior=proof();
        evidence(open(prior));
        Files.delete(renamed);
        refused(cite(prior,"declaration"),"stale_reference");
        index();
        prior=proof();
        Files.writeString(other,"package p; class Other {}");
        refused(cite(prior,"declaration"),"stale_reference");
        index();
        evidence(cite(proof(),"declaration"));
    }
}
