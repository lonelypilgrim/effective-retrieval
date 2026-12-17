package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.service.resolve.*;
import io.effective.retrieval.core.runtime.index.GenerationPublication;

class AgentFilesTest {
    @TempDir Path folder;
    Path root;
    AgentLookup lookup;
    @BeforeEach void start() throws Exception {
        root = Files.createDirectory(folder.toRealPath().resolve("work"));
        lookup = create(root);
    }
    private AgentLookup create(Path dir) {
        var project = new AgentProject(dir, p -> { throw new AssertionError("binding"); },
                Map.of(),List.of("er_lookup"),n -> n.endsWith(".java"), n -> false);
        return new AgentLookup(project, q -> { throw new AssertionError("resolve"); },
                (q,c) -> { throw new AssertionError("ranking"); });
    }
    Path put(String path,String data) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file,data);
    }
    Map<String,Object> query(Object... entries) {
        var args = new LinkedHashMap<String,Object>();
        for (int i=0;i<entries.length;i+=2) args.put((String)entries[i],entries[i+1]);
        var out = lookup.lookup(args);
        assertThat(ResponseJson.toJson(out).getBytes(UTF_8).length)
                .isLessThanOrEqualTo((int)args.getOrDefault("maxBytes",args.containsKey("sourceScope") ? 1200 : 4096));
        return out;
    }
    Map<String,Object> file(String name,Object... opts) {
        var items = new ArrayList<>(List.<Object>of("mode","file","query",name));
        items.addAll(Arrays.asList(opts));
        return query(items.toArray());
    }
    Map<String,Object> find(String scope,Object... opts) {
        var items = new ArrayList<>(List.<Object>of("mode","literal","query","needle","sourceScope",scope));
        items.addAll(Arrays.asList(opts));
        return query(items.toArray());
    }
    @SuppressWarnings("unchecked")
    List<Map<String,Object>> rows(Map<String,Object> page) {
        assertThat(page).doesNotContainKey("error");
        var result = new ArrayList<Map<String,Object>>();
        result.addAll((List<Map<String,Object>>)page.getOrDefault("rows",List.of()));
        for (var group : (List<Map<String,Object>>)page.getOrDefault("groups",List.of())) {
            for (var row : (List<Map<String,Object>>)group.get("rows")) {
                var copy = new HashMap<>(row);
                copy.put("path",group.get("path"));
                result.add(copy);
            }
        }
        return result;
    }
    List<String> paths(Map<String,Object> page) {
        return rows(page).stream().map(r -> (String)r.get("path")).toList();
    }

    @Test void exactAndLiteralWildcards() throws Exception {
        put("X.java","");
        put("X.java.bak","");
        put("abcX.java","");
        put("a/X.java","");
        put("a/b/X.java","");
        put("b/yX.java","");
        put("a/AX.java","");
        // Keep the case pair on sensitive stores and a distinct lowercase suffix elsewhere.
        String lower=Files.exists(root.resolve("a/x.java")) ? "a/lowx.java" : "a/x.java";
        put(lower,"");
        put("a/*.java","");
        put("a/?.java","");
        assertThat(paths(file("X.java"))).containsExactly("X.java","a/X.java","a/b/X.java","X.java.bak","a/AX.java");
        assertThat(paths(file("X.java","fileMatch","exact"))).containsExactly("X.java","a/X.java","a/b/X.java");
        assertThat(paths(file("a/X.java","fileMatch","exact"))).containsExactly("a/X.java");
        assertThat(paths(file("?.java","fileMatch","exact"))).containsExactly("a/?.java");
        assertThat(paths(file("*.java","fileMatch","partial"))).containsExactly("a/*.java");
        assertThat(paths(file("a/*.java","fileMatch","glob"))).containsExactly("a/*.java","a/?.java","a/AX.java","a/X.java",lower);
        assertThat(paths(file("a/?X.java","fileMatch","glob"))).containsExactly("a/AX.java");
        assertThat(paths(file("a/**/X.java","fileMatch","glob"))).containsExactly("a/X.java","a/b/X.java");
        assertThat(paths(file("**/X.java","fileMatch","glob"))).containsExactly("X.java","a/X.java","a/b/X.java");
        assertThat(paths(file("a/**/b/**/X.java","fileMatch","glob"))).containsExactly("a/b/X.java");
        assertThat(paths(file("a/??.java","fileMatch","glob"))).containsExactly("a/AX.java");
        assertThat(paths(file("b/**/x*.java"))).isEmpty();
        assertThat(paths(file("a/","limit",20))).hasSize(6);
        assertThat(paths(file("x.java"))).containsExactly(lower);
        if (!lower.equals("a/x.java")) {
            assertThat(Files.isSameFile(root.resolve("a/x.java"),root.resolve("a/X.java"))).isTrue();
            assertThat(paths(file("a/x.java","fileMatch","exact"))).isEmpty();
        }
        assertThat(paths(file("z"))).isEmpty();
    }

    @Test void cursorBindsPathSetAndControls() throws Exception {
        put("a.java","needle");
        put("b.java","needle");
        put("c.java","needle");
        var first = file("java","limit",1);
        assertThat(first).containsEntry("mode","file").containsEntry("truncated",true);
        assertThat(paths(first)).containsExactly("a.java");
        var cursor = first.get("fileCursor");
        assertThat(cursor).isInstanceOf(String.class);
        assertThat(file("java","limit",1)).isEqualTo(first);
        var second = file("java","limit",1,"fileCursor",cursor);
        assertThat(paths(second)).containsExactly("b.java");
        assertThat(second.get("fileCursor")).isNotEqualTo(cursor);
        var last = file("java","limit",1,"fileCursor",second.get("fileCursor"));
        assertThat(paths(last)).containsExactly("c.java");
        assertThat(last).containsEntry("truncated",false).doesNotContainKey("fileCursor");
        assertThat(file("java","fileCursor",cursor)).containsEntry("error","stale_search");
        assertThat(file("java","limit",1,"maxBytes",1200,"fileCursor",cursor)).containsEntry("error","stale_search");
        assertThat(file("ja","limit",1,"fileCursor",cursor)).containsEntry("error","stale_search");
        assertThat(file("java","limit",1,"fileMatch","partial","fileCursor",cursor)).containsEntry("error","stale_search");
        assertThat(file("java","limit",1,"fileCursor",cursor+"x")).containsKey("error");
        assertThat(find(".","limit",1,"sourceCursor",cursor)).containsEntry("error","stale_search");
        put("d.java","");
        assertThat(file("java","limit",1,"fileCursor",cursor)).containsEntry("error","stale_search");
        Files.delete(root.resolve("d.java"));
        assertThat(file("java","limit",1,"fileCursor",cursor)).isEqualTo(second);
        Files.delete(root.resolve("b.java"));
        assertThat(file("java","limit",1,"fileCursor",cursor)).containsEntry("error","stale_search");
    }

    @Test void projectIdentityIsNotInterchangeable() throws Exception {
        var other = Files.createDirectory(root.resolveSibling("other"));
        for (String name : List.of("a.java","b.java")) {
            put(name,"needle");
            Files.writeString(other.resolve(name),"needle");
        }
        var p = file("java","limit",1);
        var q = find(".","limit",1);
        var r = rows(q).getFirst().get("expandMatch");
        lookup = create(other);
        assertThat(file("java","limit",1,"fileCursor",p.get("fileCursor"))).containsEntry("error","stale_search");
        assertThat(find(".","limit",1,"sourceCursor",q.get("sourceCursor"))).containsEntry("error","stale_search");
        assertThat(find(".","limit",1,"expandMatch",r)).containsEntry("error","stale_search");
        Files.move(other,other.resolveSibling("moved"));
        Files.createDirectory(other);
        assertThat(find(".")).containsEntry("error","project_unavailable");
        assertThat(file("java")).containsEntry("error","project_unavailable");
    }

    @Test void scopesOnlyObserveRegularJava() throws Exception {
        for (var name : List.of("build","out",".git",".hidden","target","node_modules")) {
            put("src/"+name+"/Bad.java","needle");
            assertThat(find("src/"+name)).containsKey("error");
        }
        put("src/F.java","// needle");
        put("src/f.JAVA","needle");
        put("src/K.kt","needle");
        put("src/.java","needle");
        put("src2/R.java","needle");
        assertThat(paths(file(".java"))).containsExactly("src/F.java","src2/R.java");
        assertThat(paths(find("src"))).containsExactly("src/F.java");
        assertThat(paths(find("src/F.java"))).containsExactly("src/F.java");
        assertThat(paths(find("."))).containsExactly("src/F.java","src2/R.java");
        assertThat(find("src/f.java")).containsEntry("error","scope_unavailable");
        assertThat(find("src/K.kt")).containsEntry("error","scope_unavailable");
        assertThat(find("src/F.java/x")).containsKey("error");
        assertThat(find("Src")).containsKey("error");
        assertThat(find("src/no")).containsKey("error");
        assertThat(find("src2")).containsEntry("status","matches");
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    @Test void currentSearchSkipsOnlyUnsafeNamesAndPreservesCaseAndOrder() throws Exception {
        put("A/B.java","needle B");
        put("a/B.java","needle b");
        put("nested/file:stream.java","needle forbidden");
        put("ambiguous./Hidden.java","needle hidden");
        var page=find(".");
        assertThat(page).containsEntry("status","incomplete");
        assertThat(page).containsEntry("truncated",true);
        assertThat(page.toString()).contains("unsafe_entry").doesNotContain("forbidden","hidden");
        if (Files.isSameFile(root.resolve("A"),root.resolve("a"))) {
            assertThat(paths(page)).containsExactly("A/B.java");
            assertThat(find("a")).containsEntry("error","scope_unavailable");
        } else {
            assertThat(paths(page)).containsExactly("A/B.java","a/B.java");
            assertThat(paths(find("a"))).containsExactly("a/B.java");
        }
        assertThat(find("nested/file:stream.java")).containsEntry("error","scope_unavailable");
        assertThat(find("ambiguous.")).containsEntry("error","scope_unavailable");
        assertThat(paths(find("A/B.java"))).containsExactly("A/B.java");
        assertThat(paths(file("B.java"))).contains("A/B.java");
        assertThat(paths(file("java"))).doesNotContain("nested/file:stream.java","ambiguous./Hidden.java");
        assertThat(find("A")).doesNotContainKey("diagnostics");
    }

    @Test void nestedScopeKeepsItsEntireDiscoveryAllowance() throws Exception {
        var chosen=put("src/demo/Chosen.java","needle");
        var dir=chosen.getParent();
        for(int i=1;i<50000;i++) Files.createFile(dir.resolve("f"+i));
        var page=find("src/demo");
        assertThat(page).containsEntry("status","matches");
        assertThat(paths(page)).containsExactly("src/demo/Chosen.java");
        assertThat(page).doesNotContainKey("diagnostics");
        Files.createFile(dir.resolve("overflow"));
        var failed=find("src/demo");
        assertThat(failed).containsEntry("error","scope_unavailable");
        assertThat(failed).doesNotContainKeys("rows","observed");
    }

    @Test void linksAndUnsafeNames() throws Exception {
        var foreign = Files.writeString(folder.resolve("outside"),"needle foreign");
        put("src/Real.java","needle");
        Files.createSymbolicLink(root.resolve("loop"),root);
        Files.createSymbolicLink(root.resolve("in"),root.resolve("src"));
        Files.createSymbolicLink(root.resolve("src/link.java"),foreign);
        Files.createLink(root.resolve("src/hard.java"),foreign);
        put("src/new\nline.java","needle foreign");
        put("src/x\\y.java","needle foreign");
        var all = find(".");
        assertThat(paths(all)).containsExactly("src/Real.java");
        assertThat(all.toString()).doesNotContain("foreign");
        assertThat(all).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(paths(file("java"))).containsExactly("src/Real.java");
        assertThat(file("java")).containsEntry("truncated",true);
        assertThat(find("loop")).containsEntry("error","scope_unavailable");
        assertThat(find("in/Real.java")).containsEntry("error","scope_unavailable");
        assertThat(find("src/link.java")).containsEntry("error","scope_unavailable");
        assertThat(find("src/hard.java")).containsEntry("error","scope_unavailable");
        assertThat(query("query","needle","mode","literal")).containsEntry("error","scope_unavailable");
        assertThat(find("src/Real.java")).containsEntry("truncated",false);
    }

    @ParameterizedTest
    @ValueSource(strings={"../x","/x","./x","x//y","x/./y","x/../y","a\\b","a\u0000b","\n"," "})
    void pathsCannotEscape(String value) {
        assertThat(find(value)).containsKey("error");
        assertThat(file(value)).containsKey("error");
    }

    @Test void noPartialDataOnUnboundedTree() throws Exception {
        put("a/".repeat(33)+"Z.java","needle");
        put("A.java","needle");
        assertThat(find(".")).containsEntry("error","scope_unavailable");
        assertThat(file(".java")).containsEntry("error","scope_unavailable");
        assertThat(query("query","needle","mode","literal")).containsEntry("error","scope_unavailable");
        assertThat(paths(find("A.java"))).containsExactly("A.java");
    }

    @Test void invalidBytesAndOversizedInputsRemainVisible() throws Exception {
        put("A.java","needle");
        put("B.java","needle\u0000secret");
        Files.write(put("C.java",""),new byte[]{(byte)0xff});
        put("D.java","needle"+"!".repeat(2<<20));
        var page = find(".");
        assertThat(page).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(paths(page)).containsExactly("A.java");
        assertThat(page.toString()).doesNotContain("secret");
        assertThat(page.get("diagnostics").toString()).isNotEqualTo("[]");
        assertThat(find("D.java")).containsEntry("truncated",true);
        assertThat(find("B.java")).containsEntry("truncated",true);
        assertThat(find("C.java")).containsEntry("truncated",true);
        assertThat(paths(find("B.java"))).isEmpty();
    }

    @Test void completeLinesAndContextRemainVerbatim() throws Exception {
        put("Foo.java","0\r\n  1\r\n  👋needle needle\t\r\n\tthree\r\n四\r\nsix\r\n");
        var page = find(".");
        assertThat(page).containsEntry("mode","literal").containsEntry("status","matches");
        assertThat(page).containsEntry("observed",1).containsEntry("truncated",false);
        assertThat(page).doesNotContainKey("sourceCursor");
        var hit = rows(page).getFirst();
        assertThat(hit).containsEntry("path","Foo.java").containsEntry("line",3);
        assertThat(hit).containsEntry("snippet","  👋needle needle\t").containsEntry("start",1);
        assertThat(hit.get("lines")).isEqualTo(List.of("0","  1","  👋needle needle\t","\tthree","四"));
        var more = find(".","expandMatch",hit.get("expandMatch"));
        assertThat(rows(more)).containsExactly(hit);
        assertThat(more).doesNotContainKey("sourceCursor");
        assertThat(find(".","sourceCursor",hit.get("expandMatch"))).containsEntry("error","stale_search");
        assertThat(find(".","expandMatch",hit.get("expandMatch"),"maxBytes",2000)).containsEntry("error","stale_search");
        assertThat(find("Foo.java","expandMatch",hit.get("expandMatch"))).containsEntry("error","stale_search");
    }

    @Test void rotationAndStaleness() throws Exception {
        var a = put("A.java","needle1\nneedle2\nneedle3\n");
        put("B.java","n\nneedle4");
        var c = put("C.java","other");
        var first = find(".","limit",2);
        assertThat(paths(first)).containsExactly("A.java","B.java");
        assertThat(first).containsEntry("remaining",2).containsEntry("observed",4);
        var x = rows(first).getLast().get("expandMatch");
        var p = first.get("sourceCursor");
        var last = find(".","limit",2,"sourceCursor",p);
        assertThat(paths(last)).containsExactly("A.java","A.java");
        assertThat(rows(last).getLast()).containsEntry("line",3).containsEntry("snippet","needle3");
        assertThat(last).containsEntry("truncated",false);
        assertThat(last).doesNotContainKey("sourceCursor");
        assertThat(rows(find(".","limit",2,"expandMatch",x)).getFirst().get("lines")).isEqualTo(List.of("n","needle4"));
        assertThat(find(".","limit",2,"expandMatch",p)).containsEntry("error","stale_search");
        assertThat(find(".","limit",2,"sourceCursor",x)).containsEntry("error","stale_search");
        assertThat(find(".","limit",2,"query","needle1","sourceCursor",p)).containsEntry("error","stale_search");
        Files.writeString(c,"Other");
        assertThat(find(".","limit",2,"sourceCursor",p)).containsEntry("error","stale_search");
        Files.writeString(c,"other");
        assertThat(find(".","limit",2,"sourceCursor",p)).isEqualTo(last);
        Files.writeString(a,"needle9\nneedle2\nneedle3\n");
        assertThat(find(".","limit",2,"sourceCursor",p)).containsEntry("error","stale_search");
        assertThat(find(".","limit",2,"expandMatch",x)).containsEntry("error","stale_search");
    }

    @Test void boundedDensePages() throws Exception {
        String path = "p".repeat(128)+".java";
        put(path,"needle你好\n".repeat(110));
        var page = find(".");
        assertThat(page).containsKey("groups").doesNotContainKey("rows");
        assertThat(page).containsEntry("observed",100).containsEntry("status","incomplete");
        int i = 0;
        var cursors = new HashSet<>();
        while (true) {
            var items = rows(page);
            assertThat(items).isNotEmpty();
            assertThat(items.size()).isLessThanOrEqualTo(20);
            for (var item:items) {
                assertThat(item).containsEntry("line",++i).containsEntry("path",path);
                assertThat(item).containsEntry("snippet","needle你好");
                assertThat(item).doesNotContainKey("lines");
                assertThat(cursors.add(item.get("expandMatch"))).isTrue();
            }
            assertThat(page).containsEntry("remaining",100-i);
            if (!page.containsKey("sourceCursor")) break;
            assertThat(cursors.add(page.get("sourceCursor"))).isTrue();
            page = find(".","sourceCursor",page.get("sourceCursor"));
        }
        assertThat(i).isEqualTo(100);
        assertThat(page).containsEntry("truncated",true);
    }

    @Test void recoverFromOversizedLine() throws Exception {
        put("A.java","needle"+"雪".repeat(40000)+"\nneedle\n");
        var first = find(".","maxBytes",32768);
        assertThat(first).containsEntry("skipped",1).containsEntry("status","incomplete");
        assertThat(first).containsEntry("remaining",1).containsEntry("truncated",true);
        assertThat(rows(first)).isEmpty();
        var last = find(".","maxBytes",32768,"sourceCursor",first.get("sourceCursor"));
        assertThat(rows(last).getFirst()).containsEntry("line",2).containsEntry("snippet","needle");
        var expand = rows(last).getFirst().get("expandMatch");
        assertThat(find(".","maxBytes",32768,"expandMatch",expand)).containsEntry("error","increase_max_bytes");
        assertThat(find(".","maxBytes",32768,"expandMatch",expand).get("next").toString()).contains("read");
    }

    @Test void wholeObservationRotatesBeforeGlobalHitCap() throws Exception {
        for (int i=0;i<101;i++) put("m%03d.java".formatted(i),"needle\n".repeat(100));
        var page=find(".","maxBytes",32768);
        assertThat(page).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(page).containsEntry("observed",10000).containsEntry("remaining",9980);
        assertThat(page.get("diagnostics").toString()).contains("hit_cap").doesNotContain("file_hit_cap");
        assertThat(rows(page)).hasSize(20);
        assertThat(paths(page).getFirst()).isEqualTo("m000.java");
        assertThat(paths(page).getLast()).isEqualTo("m019.java");
        assertThat(rows(page).stream().map(h -> h.get("line"))).containsOnly(1);
        for (int i=0;i<5;i++) {
            page=find(".","maxBytes",32768,"sourceCursor",page.get("sourceCursor"));
            assertThat(rows(page)).hasSize(20);
            assertThat(page.get("remaining")).isEqualTo(9960-20*i);
        }
        assertThat(rows(page).getFirst()).containsEntry("path","m100.java").containsEntry("line",1);
        assertThat(rows(page).get(1)).containsEntry("path","m000.java").containsEntry("line",2);
        assertThat(rows(page).getLast()).containsEntry("path","m018.java").containsEntry("line",2);
    }

    @Test void expansionHasNoBorrowedTextAcrossFileBoundaries() throws Exception {
        put("A.java","needle\nA1\nA2\nA3");
        put("B.java","B0\nB1\nB2\nneedle");
        var page=find(".");
        assertThat(page).containsEntry("observed",2).containsEntry("remaining",0);
        var first=rows(page).getFirst();
        var last=rows(page).getLast();
        assertThat(first).containsEntry("start",1).containsEntry("line",1);
        assertThat(first.get("lines")).isEqualTo(List.of("needle","A1","A2"));
        assertThat(last).containsEntry("start",2).containsEntry("line",4);
        assertThat(last.get("lines")).isEqualTo(List.of("B1","B2","needle"));
        var one=find(".","expandMatch",last.get("expandMatch"));
        assertThat(rows(one)).containsExactly(last);
        assertThat(one).doesNotContainKey("sourceCursor");
        assertThat(one).containsEntry("remaining",1);
        assertThat(one.toString()).doesNotContain("A1","A2","B0");
        assertThat(paths(find(".","query","NEEDLE"))).isEmpty();
        assertThat(paths(find(".","query","needle "))).isEmpty();
        assertThat(paths(find(".","query","A3"))).containsExactly("A.java");
    }

    @Test void oversizedCurrentFilenameStillAllowsProgress() throws Exception {
        // Short escaped POSIX names fit macOS paths. NTFS admits long UTF-16 names but no quotes.
        boolean windows=java.io.File.separatorChar=='\\';
        String longName="a" + (windows ? "\u754c" : "\"").repeat(190);
        String path=(longName+"/").repeat(windows ? 2 : 3)+"Example.java";
        assertThat(ResponseJson.toJson(path).getBytes(UTF_8).length).isGreaterThan(1024);
        put(path,"needle");
        put("z/Example.java","needle");
        var small=file("Example.java","maxBytes",1024);
        assertThat(small).containsEntry("skipped",1).containsEntry("truncated",true);
        assertThat(small).containsEntry("remaining",1).containsEntry("observed",2);
        assertThat(small).containsKey("fileCursor").doesNotContainKey("sourceCursor");
        assertThat(rows(small)).isEmpty();
        var after=file("Example.java","maxBytes",1024,"fileCursor",small.get("fileCursor"));
        assertThat(paths(after)).containsExactly("z/Example.java");
        assertThat(after).containsEntry("remaining",0);
        var wide=file("Example.java","maxBytes",32768);
        assertThat(paths(wide)).containsExactly(path,"z/Example.java");
        assertThat(wide).doesNotContainKeys("skipped","fileCursor");
        assertThat(wide).containsEntry("truncated",false);
        assertThat(find(".","maxBytes",1024)).containsEntry("skipped",1);
        assertThat(paths(find(".","maxBytes",32768))).containsExactly(path,"z/Example.java");
    }

    @Test void renderingSharesScannedBytesAcrossRepeatedHits() throws Exception {
        String header="needle\n".repeat(20);
        int cap=2<<20;
        String padding="x".repeat(cap);
        put("00.java",header+padding.substring(header.length()));
        for (int i=1;i<32;i++) put("%02d.java".formatted(i),padding);
        var opened=new HashMap<Path,Integer>();
        var bytes=new java.util.concurrent.atomic.AtomicLong();
        var args=AgentLookup.parse(Map.of("query","needle","mode","literal","sourceScope",".","maxBytes",32768));
        var scan=new AgentFiles(lookup.project(),args,source -> {
            opened.merge(source.path(),1,Integer::sum);
            return new java.io.FilterInputStream(source.open(2<<20)) {
                @Override public int read(byte[] b,int off,int len) throws java.io.IOException {
                    int n=super.read(b,off,len);
                    if (n>0) bytes.addAndGet(n);
                    return n;
                }
                @Override public int read() throws java.io.IOException {
                    int n=super.read();
                    if (n>=0) bytes.incrementAndGet();
                    return n;
                }
            };
        });
        var full=scan.page();
        assertThat(full).containsEntry("observed",20).containsEntry("truncated",false);
        assertThat(full).doesNotContainKeys("sourceCursor","diagnostics");
        assertThat(rows(full)).hasSize(20);
        assertThat(rows(full).getFirst()).containsEntry("line",1).containsEntry("snippet","needle");
        assertThat(rows(full).getLast()).containsEntry("line",20).containsEntry("snippet","needle");
        assertThat(opened).hasSize(32);
        assertThat(opened.values()).containsOnly(1);
        assertThat(bytes.get()).isEqualTo(64L<<20);
        put("zz.java","needle");
        var limited=find(".","maxBytes",32768);
        assertThat(limited).containsEntry("observed",20).containsEntry("truncated",true);
        assertThat(limited).containsEntry("status","incomplete");
        assertThat(limited.get("diagnostics").toString()).contains("byte_cap");
        assertThat(paths(limited)).containsOnly("00.java");
        assertThat(paths(find("zz.java"))).containsExactly("zz.java");
    }
}
