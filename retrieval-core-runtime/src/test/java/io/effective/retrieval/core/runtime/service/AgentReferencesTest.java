package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.attribute.*;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.*;
import io.effective.retrieval.core.runtime.output.ResponseJson;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class AgentReferencesTest {
    @TempDir Path dir;
    static final long TTL=TimeUnit.MINUTES.toNanos(10);
    Path root,path;
    AtomicLong clock=new AtomicLong();
    AgentReferences refs;
    AgentLookup lookup;
    @BeforeEach void setup() throws Exception {
        root=dir.toRealPath();
        Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
        path=write("A.java","first\nsecond\nthird\nfourth\n");
        var project=new AgentProject(root,p->{ throw new AssertionError("unnecessary bind"); },
                Map.of(),List.of("open_source","er_lookup"),s->s.endsWith(".java"),n->false);
        lookup=new AgentLookup(project,r->{ throw new AssertionError("resolver"); },
                (q,c)->{throw new AssertionError("ranker");});
        refs=new AgentReferences(lookup,(id,source,start)->0,true,true,clock::get);
    }
    Path write(String name,String text) throws Exception {
        Path target=root.resolve(name);
        Files.createDirectories(target.getParent());
        for(Path p=target.getParent();!p.equals(root);p=p.getParent())
            Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rwx------"));
        return Files.setPosixFilePermissions(Files.writeString(target,text),PosixFilePermissions.fromString("rw-------"));
    }
    Map<String,Object> select(String name,int bytes) {
        return refs.lookup(Map.of("mode","file","query",name,"references",true,"maxBytes",bytes));
    }
    String issue() {
        var page=select("A.java",1024);
        assertThat(page).doesNotContainKey("error");
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(1024);
        var ref=ResponseJson.mapper().valueToTree(page).at("/rows/0/sourceRef").asText();
        assertThat(ref).matches("[0-9a-f]{32}");
        return ref;
    }
    Map<String,Object> open(String ref) { return refs.open(Map.of("ref",ref)); }
    void valid(String ref) {
        var page=open(ref);
        assertThat(page).containsEntry("status","source").containsEntry("sourceRole","preview");
        assertThat(page).containsEntry("start",1).containsEntry("line",1);
        assertThat(page).doesNotContainKeys("id","generation");
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(4096);
    }
    void stale(String ref) {
        assertThat(open(ref)).containsEntry("error","stale_reference").containsOnlyKeys("error","next","status");
    }

    @Test void expiresAtBoundaryRegardlessOfReadsAndClockWrap() {
        clock.set(Long.MAX_VALUE-10);
        String old=issue();
        clock.addAndGet(10);
        valid(old);
        var newer=issue();
        assertThat(newer).isNotEqualTo(old);
        clock.addAndGet(TTL-11);
        valid(old);
        valid(newer);
        clock.incrementAndGet();
        stale(old);
        valid(newer);
        clock.addAndGet(9);
        valid(newer);
        clock.incrementAndGet();
        stale(newer);
        stale(old);
        valid(issue());
        refs.clear();
        stale(old);
    }

    @Test void expiryDuringRenderAndFifoLimit() {
        var registry=new AgentReferences(lookup,(i,s,n)->0,true,true,()->clock.getAndAdd(TTL/2));
        var output=registry.lookup(Map.of("mode","file","query","A.java","references",true));
        assertThat(output).doesNotContainKey("error");
        var id=ResponseJson.mapper().valueToTree(output).at("/rows/0/sourceRef").asText();
        var expired=registry.open(Map.of("ref",id));
        assertThat(expired).containsEntry("error","stale_reference");
        assertThat(expired).doesNotContainKeys("lines","path");
        var ids=new ArrayList<String>();
        for(int i=0;i<256;i++) ids.add(issue());
        assertThat(new HashSet<>(ids)).hasSize(256);
        valid(ids.getFirst());
        valid(ids.getLast());
        assertThat(refs.size()).isEqualTo(256);
        var last=issue();
        assertThat(refs.size()).isEqualTo(256);
        stale(ids.getFirst());
        valid(ids.get(1));
        valid(ids.getLast());
        valid(last);
        var newest=issue();
        stale(ids.get(1));
        valid(ids.get(2));
        valid(last);
        valid(newest);
        refs.clear();
        assertThat(refs.size()).isZero();
        stale(newest);
        stale(ids.getLast());
    }

    @Test void concurrentIssueKeepsHandlesIndependent() throws Exception {
        var tokens=new HashSet<String>();
        try(var pool=Executors.newFixedThreadPool(4)) {
            var work=new ArrayList<Future<String>>();
            for(int i=0;i<16;i++) work.add(pool.submit(this::issue));
            for(var task:work) tokens.add(task.get(15,TimeUnit.SECONDS));
            assertThat(tokens).hasSize(16);
            assertThat(refs.size()).isEqualTo(16);
            for(String token:tokens) valid(token);
        }
        refs.clear();
        for(String token:tokens) stale(token);
        assertThat(refs.size()).isZero();
    }

    @Test void incompleteOrOverBudgetSelectionsDoNotInsert() throws Exception {
        var name=("k".repeat(160)+"/").repeat(6)+"Large.java";
        write(name,"OK\n");
        var limited=select("Large.java",1024);
        assertThat(limited).containsEntry("error","response_limit");
        assertThat(limited).doesNotContainKeys("rows","sourceRef");
        assertThat(refs.size()).isZero();
        var full=select("Large.java",4096);
        assertThat(AgentLookup.size(full)).isBetween(1025,4096);
        assertThat(ResponseJson.mapper().valueToTree(full).at("/rows/0/path").asText()).isEqualTo(name);
        assertThat(refs.size()).isOne();
        write("B/A.java","different");
        assertThat(select("A.java",1024)).containsEntry("error","selection_unavailable");
        assertThat(select("Large",1024)).containsEntry("error","selection_unavailable");
        assertThat(select("*.java",1024)).containsEntry("error","selection_unavailable");
        assertThat(select("Missing.java",1024)).containsEntry("error","selection_unavailable");
        assertThat(select("B/A.java",1024)).doesNotContainKey("error");
        assertThat(refs.size()).isEqualTo(2);
        write("B/C.txt","secret");
        assertThat(select("B/C.txt",1024)).containsEntry("error","selection_unavailable");
        assertThat(refs.size()).isEqualTo(2);
        Files.createSymbolicLink(root.resolve("Hidden.java"),path);
        assertThat(select("Large.java",4096)).containsEntry("error","selection_unavailable");
        assertThat(refs.size()).isEqualTo(2);
        var normal=refs.lookup(Map.of("query","A.java"));
        assertThat(normal).containsEntry("observed",2).containsEntry("truncated",true);
        assertThat(normal.toString()).doesNotContain("sourceRef","sourceRole");
    }

    @Test void unsupportedInputsAndPermissionLossNeverRevealText() throws Exception {
        Files.writeString(path,"");
        assertThat(select("A.java",4096)).containsEntry("error","tree_incomplete");
        assertThat(refs.size()).isZero();
        Files.writeString(path,"ok");
        var id=issue();
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-rw----"));
        stale(id);
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
        stale(id);
        var second=issue();
        valid(second);
        Files.writeString(path,"ok\u0000");
        stale(second);
        var denied=select("A.java",4096);
        assertThat(denied).containsEntry("error","tree_incomplete");
        assertThat(denied.toString()).doesNotContain("ok","A.java");
        Files.writeString(path,"ok");
        stale(second);
        var newest=issue();
        Files.delete(path);
        stale(newest);
        write("A.java","ok");
        stale(newest);
        valid(issue());
    }

    @Test void handlesCannotBeForgedByChangingOneDigitOrUsingAnotherInstance() {
        String first=issue();
        String second=issue();
        var other=new AgentReferences(lookup,(i,s,n)->0,true,true,clock::get);
        assertThat(other.open(Map.of("ref",first))).containsEntry("error","stale_reference");
        assertThat(other.cite(Map.of("ref",first,"role","call"))).containsEntry("error","stale_reference");
        stale((first.startsWith("0")?"1":"0")+first.substring(1));
        valid(first);
        valid(second);
        assertThat(refs.cite(Map.of("ref",first,"role","declaration"))).containsEntry("error","stale_reference");
        assertThat(refs.size()).isEqualTo(2);
        assertThat(other.size()).isZero();
        other.clear();
        valid(first);
    }

    @Test void largeWindowFailsAtomicallyThenNarrowSucceeds() throws Exception {
        Files.writeString(path,"安全\n"+"雪".repeat(1500)+"\n\nnext\n");
        var ref=issue();
        var large=open(ref);
        assertThat(large).containsEntry("error","response_limit").doesNotContainKeys("lines","line","path");
        assertThat(large.toString()).doesNotContain("雪","安全","next\n");
        var small=refs.open(Map.of("ref",ref,"before",0,"after",0));
        assertThat(small).containsEntry("status","source").containsEntry("start",1).containsEntry("end",1);
        assertThat(small.get("lines")).isEqualTo(List.of("安全"));
        var other=refs.open(Map.of("ref",ref,"line",2,"before",0,"after",0));
        assertThat(other).containsEntry("error","response_limit");
        assertThat(other.toString()).doesNotContain("雪");
        var blank=refs.open(Map.of("ref",ref,"line",3,"before",0,"after",12));
        assertThat(blank).containsEntry("start",3).containsEntry("end",5);
        assertThat(blank.get("lines")).isEqualTo(List.of("","next",""));
        assertThat(refs.size()).isOne();
        var end=refs.open(Map.of("ref",ref,"line",5,"before",1,"after",12));
        assertThat(end).containsEntry("start",4).containsEntry("line",5).containsEntry("end",5);
        assertThat(end.get("lines")).isEqualTo(List.of("next",""));
        Files.writeString(path,"X".repeat(5000));
        stale(ref);
        var huge=issue();
        assertThat(open(huge)).containsEntry("error","response_limit").doesNotContainKey("lines");
    }

    @Test void wholeWindowHonorsIndependentSidesAndExactText() throws Exception {
        StringBuilder source=new StringBuilder();
        for(int n=1;n<=30;n++) source.append("  line\t").append(n).append("\r\n");
        Files.writeString(path,source);
        var ref=issue();
        var middle=refs.open(Map.of("ref",ref,"line",15,"before",12,"after",12));
        assertThat(middle).containsEntry("start",3).containsEntry("end",27).containsEntry("line",15);
        var actual=(List<?>)middle.get("lines");
        assertThat(actual).hasSize(25);
        for(int n=3;n<=27;n++) assertThat(actual.get(n-3)).isEqualTo("  line\t"+n);
        var left=refs.open(Map.of("ref",ref,"line",15,"before",2,"after",0));
        assertThat(left.get("lines")).isEqualTo(List.of("  line\t13","  line\t14","  line\t15"));
        var right=refs.open(Map.of("ref",ref,"line",30,"before",0,"after",3));
        assertThat(right.get("lines")).isEqualTo(List.of("  line\t30",""));
        assertThat(right).containsEntry("start",30).containsEntry("end",31);
        assertThat(open(ref).get("lines")).isEqualTo(List.of("  line\t1","  line\t2","  line\t3","  line\t4"));
    }
    @Test void statementRequestShapeBeforeHandleAndRole() {
        var ref=issue();
        var missing="a".repeat(32);
        for(Object q:List.of(123,false,""," ","foo\nbar","x".repeat(513))) {
            var question=Map.<String,Object>of("ref",missing,"statementQuery",q);
            assertThat(refs.open(question)).containsEntry("error","invalid_request");
            assertThat(refs.cite(question)).containsEntry("error","invalid_request");
        }
        assertThat(refs.open(Map.of("ref",missing,"statementQuery","save image"))).containsEntry("error","stale_reference");
        assertThat(refs.open(Map.of("ref",missing,"line",1,"statementQuery","save image"))).containsEntry("error","invalid_request");
        var request=Map.<String,Object>of("ref",ref,"statementQuery","save image");
        assertThat(refs.open(request)).containsEntry("error","invalid_request");
        valid(ref);
        clock.set(TTL);
        assertThat(refs.open(request)).containsEntry("error","stale_reference");
        assertThat(refs.size()).isZero();
        assertThat(refs.open(request)).containsEntry("error","stale_reference");
    }
    @Test void preserveLineEndingKnowledgeOnlyDuringTreeCheck() throws Exception {
        write("A.java","a\r\nb\nc");
        var owner=lookup.project();
        assertThat(ReferenceTree.checked(owner,"A.java",tree->Boolean.valueOf(tree.unsupportedWindows().isEmpty())).booleanValue()).isTrue();
        write("A.java","a\rb\nc");
        boolean bare=ReferenceTree.checked(owner,"A.java",tree->{
            assertThat(tree.required("A.java")).isEqualTo("a\nb\nc");
            return tree.unsupportedWindows().contains("A.java");
        });
        assertThat(bare).isTrue();
    }

    @Test void combinedPreviewRemainsEphemeralUnlessExplicitlyRequested() throws Exception {
        var options=new HashMap<String,Object>(Map.of("mode","file","query","A.java","inline",true));
        for(String strength:List.of("file","strict")) {
            refs.clear();
            options.put("verification",strength);
            options.remove("references");
            var first=refs.lookup(options);
            assertThat(first).containsEntry("status","matches");
            assertThat(first.toString()).contains("first","fourth","sourceRole=preview").doesNotContain("sourceRef","citation");
            assertThat(refs.size()).isZero();
            options.put("references",true);
            var granted=refs.lookup(options);
            assertThat(refs.size()).isOne();
            var row=(Map<?,?>)((List<?>)granted.get("rows")).getFirst();
            var opened=refs.open(Map.of("ref",row.get("sourceRef")));
            assertThat(row.get("source")).isEqualTo(opened);
            assertThat(opened).containsEntry("start",1).containsEntry("end",4);
            assertThat(opened.get("lines")).isEqualTo(List.of("first","second","third","fourth"));
            assertThat(refs.size()).isOne();
        }
    }

    @Test void noPublicationOrHiddenGrantWhenInlineWouldOverflow() throws Exception {
        for(String mode:List.of("file","strict")) {
            var options=Map.<String,Object>of("mode","file","query","A.java","inline",true,
                    "references",true,"verification",mode,"maxBytes",1024);
            for(int n:List.of(460,2200)) {
                Files.writeString(path,"€".repeat(n)+"\n");
                var answer=refs.lookup(options);
                assertThat(answer).containsOnlyKeys("status","error","next").containsEntry("error","response_limit");
                assertThat(answer.toString()).doesNotContain("€","sourceRef","A.java");
                assertThat(refs.size()).isZero();
            }
            Files.writeString(path,"ok\n");
            assertThat(refs.lookup(options)).containsEntry("status","matches");
            assertThat(refs.size()).isOne();
            refs.clear();
        }
    }

    @Test void combinedShapePrecedesConsumerGateBeforeBinding() {
        for(boolean open:List.of(false,true)) {
            var blocked=new AgentReferences(lookup,null,open,!open,clock::get);
            var args=new HashMap<String,Object>(Map.of("mode","symbol","query","Missing","inline",true));
            assertThat(blocked.lookup(args)).containsEntry("error","references_unavailable");
            for(String key:List.of("limit","role","statementQuery","line","sourceScope","before","after")) {
                args.put(key,1);
                assertThat(blocked.lookup(args)).containsEntry("error","invalid_request");
                args.remove(key);
            }
            for(Object flag:List.of(false,"true",1)) {
                args.put("inline",flag);
                assertThat(blocked.lookup(args)).containsEntry("error","invalid_request");
            }
            args.put("inline",true);
            args.put("references",false);
            assertThat(blocked.lookup(args)).containsEntry("error","invalid_request");
            assertThat(blocked.size()).isZero();
        }
    }
}
