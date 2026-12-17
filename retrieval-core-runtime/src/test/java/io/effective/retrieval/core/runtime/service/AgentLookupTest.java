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

class AgentLookupTest {
    @TempDir Path dir;
    Path root;
    AgentProject session;
    AgentLookup lookup;
    int calls;
    String generation;
    String freshness = "FRESH";
    ResolveSymbolOutcome result;
    AgentNavigationResponse<RankedResult> page;
    ResolveSymbolRequest request;
    String term;
    RetrievalControls controls;

    @BeforeEach void setup() throws Exception {
        root = dir.toRealPath();
        session = new AgentProject(root,p -> {
            calls++;
            return new RetrievalStatus(generation,generation,freshness,List.of(),"SUCCEEDED",
                    p.toString(),null,null,null,null,null,null,null);
        },Map.of(),List.of("er_lookup"),s -> s.endsWith(".java"),s -> false);
        lookup = new AgentLookup(session,q -> {
            request = q;
            return result;
        },(q,c) -> {
            term = q;
            controls = c;
            return page;
        });
    }

    private void publish() throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        Files.writeString(root.resolve("Model.java"),"class Model {}");
        var service = RetrievalRuntimeFactory.withPlugins(List.of()).create(root);
        try { service.indexProject(root); } finally { service.release(); }
        generation = GenerationPublication.inspect(root).generation();
        assertThat(generation).isNotBlank();
    }
    Map<String,Object> ask(String text,Object... options) {
        var args = new HashMap<String,Object>();
        args.put("query",text);
        for(int i=0;i<options.length;i+=2) args.put((String)options[i],options[i+1]);
        return lookup.lookup(args);
    }
    void reject(String query,Object... options) {
        var reply = ask(query,options);
        assertThat(reply).containsEntry("error","invalid_request").containsEntry("status","error");
        assertThat(reply).doesNotContainKeys("generation","rows");
        assertThat(reply.get("next").toString()).isNotBlank();
        assertThat(calls).isZero();
    }
    @Test void refuseAmbiguousControls() {
        reject(null);
        reject("");
        reject("  ");
        reject("A\nB");
        reject("A\rB");
        reject("a".repeat(1025));
        reject("foo","mode",1);
        reject("foo","mode","Symbol");
        reject("foo","mode",null);
        reject("foo","path","a");
        reject("foo","mode","symbol","fileMatch","exact");
        reject("foo","fileMatch","unknown");
        reject("foo","fileMatch",null);
        reject("foo","mode","literal","fileCursor","x");
        reject("foo","fileMatch","indexed","fileCursor","x");
        reject("foo","mode","description","fileCursor","x");
        reject("foo","fileMatch","exact","fileCursor",false);
        reject("foo","sourceScope",".");
        reject("foo()","sourceScope",".");
        reject("foo","mode","literal","sourceScope",42);
        reject("foo","mode","literal","sourceCursor","x");
        reject("foo","mode","literal","expandMatch","x");
        reject("foo","mode","literal","sourceScope",".","expandMatch","t","sourceCursor","t");
        reject("foo","mode","literal","sourceScope",".","sourceCursor","");
        reject("foo","mode","literal","sourceScope",".","expandMatch","x".repeat(160));
        reject("foo","mode","literal","sourceScope",".","minScore",0);
        reject("foo","mode","literal","sourceScope",".","fileMatch","exact");
        reject("foo","minScore",0.5);
        reject("foo","mode","description","minScore",1.1);
        reject("foo","mode","description","minScore",-0.1);
        reject("foo","mode","description","minScore",Double.NaN);
        reject("foo","mode","description","minScore",Double.POSITIVE_INFINITY);
        reject("foo","mode","description","minScore","0.1");
        reject("foo","mode","description","minScore",false);
        reject("foo","mode","description","minScore",null);
        reject("foo","limit",0);
        reject("foo","limit",21);
        reject("foo","limit",2.2);
        reject("foo","limit",4294967297L);
        reject("foo","limit","20");
        reject("foo","limit",null);
        reject("foo","maxBytes",1023);
        reject("foo","maxBytes",32769);
        reject("foo","maxBytes",true);
        reject("foo","maxBytes",2048.1);
        reject("foo","maxBytes","1200");
        reject("foo","maxBytes",null);
        assertThat(lookup.lookup(Map.of())).containsEntry("error","invalid_request");
        assertThat(lookup.lookup(Map.of("query",true))).containsEntry("error","invalid_request");
    }

    @Test void routes() throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        Files.writeString(root.resolve("X.java"),"class X { void foo() {} }\n");
        for(String name:List.of("X.java","src/test","test.yaml","a.properties","x.md","x.gradle.kts",
                "x.sql","x.xml","x.txt","x.js","f.scala","X.kt","X.py","page.jsp","x.json","c.toml","x.ts")) {
            assertThat(ask(name)).containsEntry("mode","file").doesNotContainKey("error");
        }
        assertThat(ask("foo","fileMatch","partial")).containsEntry("mode","file");
        assertThat(ask("foo()")).containsEntry("mode","literal");
        assertThat(ask("\"foo\"")).containsEntry("mode","literal");
        assertThat(ask("foo","mode","literal")).containsEntry("mode","literal");
        assertThat(ask("X.java","mode","description")).containsEntry("mode","description");
        assertThat(ask("a.b.Foo#bar")).containsEntry("mode","symbol");
        assertThat(ask("a.b.Foo.bar")).containsEntry("mode","symbol");
        assertThat(ask("名称")).containsEntry("mode","symbol");
        assertThat(ask("foo!")).containsEntry("mode","description");
        assertThat(ask("find x.java by path")).containsEntry("mode","description");
        assertThat(ask("read/write file")).containsEntry("mode","description");
        assertThat(ask("foo()","mode","symbol")).containsEntry("mode","symbol");
        assertThat(ask("save a value")).containsEntry("error","index_unavailable");
        assertThat(ask("foo")).containsEntry("error","index_unavailable");
        assertThat(ask("X.java","fileMatch","indexed")).containsEntry("error","index_unavailable");
        assertThat(calls).isZero();
        assertThat(request).isNull();
        assertThat(term).isNull();
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    ResolvedRef ref(int i) {
        return new ResolvedRef("a"+i,"method","submit","p.Foo.submit",Confidence.HEURISTIC,List.of(),"Foo.java",i);
    }
    @Test void symbolCandidatesNeverBecomeUniqueWhenClipped() throws Exception {
        publish();
        result = ResolveSymbolOutcome.candidates(List.of(ref(1),ref(2)),3,generation,GenerationFreshnessState.CURRENT,List.of());
        var out = ask("p.Foo.submit","limit",1);
        assertThat(out).containsEntry("mode","symbol").containsEntry("status","ambiguous");
        assertThat(out).containsEntry("truncated",true).containsEntry("generation",generation);
        assertThat(out).doesNotContainKeys("selected","unique");
        assertThat(out.get("rows").toString()).contains("a1","submit","HEURISTIC").doesNotContain("a2");
        assertThat(request.name()).isEqualTo("p.Foo.submit");
        assertThat(request.kind()).isNull();
        assertThat(term).isNull();
        assertThat(calls).isEqualTo(2);
        result = ResolveSymbolOutcome.unique(ref(2),generation,GenerationFreshnessState.CURRENT,List.of());
        var single = ask("Foo");
        assertThat(single).containsEntry("status","unique").containsEntry("truncated",false);
        assertThat(single.get("rows").toString()).contains("a2","p.Foo.submit","method");
        result = ResolveSymbolOutcome.none(generation,GenerationFreshnessState.CURRENT,List.of());
        var empty = ask("Foo");
        assertThat(empty).containsEntry("status","no_candidates").containsEntry("truncated",false);
        assertThat(empty).doesNotContainKey("noCallers");
        assertThat(calls).isEqualTo(6);
    }

    @Test void failOnChangedOrStalePublication() throws Exception {
        publish();
        result = ResolveSymbolOutcome.unique(ref(1),"old",GenerationFreshnessState.CURRENT,List.of());
        assertThat(ask("Foo")).containsEntry("error","index_unavailable").doesNotContainKey("rows");
        result = ResolveSymbolOutcome.unique(ref(1),generation,GenerationFreshnessState.NOT_INDEXED,List.of());
        assertThat(ask("Foo")).containsEntry("error","index_unavailable").doesNotContainKey("rows");
        page = new AgentNavigationResponse<>("old",List.of(),"",List.of(),false,0,null,List.of());
        assertThat(ask("find x")).containsEntry("error","index_unavailable").doesNotContainKey("rows");
        var changed = new AgentLookup(session,q -> {
            freshness = "STALE";
            return ResolveSymbolOutcome.unique(ref(1),generation,GenerationFreshnessState.CURRENT,List.of());
        }, (q,c) -> page);
        var out = changed.lookup(Map.of("query","Foo"));
        assertThat(out).containsEntry("error","index_unavailable").doesNotContainKey("rows");
        request = null;
        term = null;
        assertThat(ask("Foo")).containsEntry("error","index_unavailable");
        assertThat(ask("foo bar")).containsEntry("error","index_unavailable");
        assertThat(ask("foo.java","fileMatch","indexed")).containsEntry("error","index_unavailable");
        assertThat(request).isNull();
        assertThat(term).isNull();
        assertThat(ask("Model.java")).containsEntry("status","matches");
    }

    RankedResult rank(String id,double score,int rank) {
        return new RankedResult(id,id,MatchPhase.BM25,rank,score,List.of(),"test");
    }

    @Test void rankedResultsUseInclusiveThresholdAndKeepOrder() throws Exception {
        publish();
        page = new AgentNavigationResponse<>(generation,List.of(rank("first",0.8,1),rank("second",0.5,2),
                rank("third",0.2,3)),"",List.of(),false,0,null,List.of());
        var all = ask("find x");
        assertThat(all).containsEntry("mode","description").containsEntry("status","leads");
        assertThat(all).containsEntry("truncated",false).containsEntry("generation",generation);
        assertThat(term).isEqualTo("find x");
        assertThat(request).isNull();
        assertThat(controls.maxResults()).isEqualTo(20);
        assertThat(all.get("rows").toString()).contains("first","second","third","BM25","HEURISTIC");
        var filtered = ask("find x","minScore",0.5);
        assertThat(filtered.get("rows").toString()).contains("first","second").doesNotContain("third");
        assertThat(filtered).containsEntry("filtered",1);
        var clipped = ask("find x","limit",1);
        assertThat(clipped).containsEntry("truncated",true);
        assertThat(clipped.get("rows").toString()).contains("first").doesNotContain("second","third");
        var none = ask("find x","minScore",1);
        assertThat(none).containsEntry("filtered",3).containsEntry("status","no_candidates");
        assertThat(none).doesNotContainKey("proof");
        var files = ask("p/A.java","fileMatch","indexed");
        assertThat(files).containsEntry("mode","file").containsEntry("status","no_candidates");
        assertThat(term).isEqualTo("A.java");
        assertThat(files).doesNotContainKey("fileCursor");
        page = new AgentNavigationResponse<>(generation,List.of(rank("x".repeat(1200),0.7,1)),
                "",List.of(),false,0,null,List.of());
        assertThat(ask("find x","maxBytes",1024)).containsEntry("error","increase_max_bytes");
        var longer = ask("find x","maxBytes",32768);
        assertThat(longer).containsEntry("status","leads");
        assertThat(ResponseJson.toJsonRaw(longer).getBytes(UTF_8).length).isLessThan(32768);
    }

    @Test void indexedFilesDeduplicateOnlyFullPathsAndKeepRankOrder() throws Exception {
        publish();
        var hits = new ArrayList<RankedResult>();
        int index=0;
        for (String path:List.of("z/Model.java","a/OtherModel.java","a/Model.java","z/Model.java","Model.java")) {
            var loc=new SourceLocation(path,11,18,RangePrecision.ARTIFACT_RANGE,CoordinateSource.PRIMARY_EVIDENCE);
            String id="method"+(++index);
            hits.add(new RankedResult(id,id,"submit","p.Model.submit",MatchPhase.EXACT,index,1.0,
                    List.of(),path,true,"",Confidence.HEURISTIC,List.of(),"method",null,null,loc,null,null,List.of(),0));
        }
        page=new AgentNavigationResponse<>(generation,hits,"",List.of(),true,0,new ContinuationMetadata("next",5,null,List.of(),true,List.of()),List.of());
        var all=ask("Model.java","fileMatch","indexed");
        assertThat(all).containsEntry("generation",generation).containsEntry("mode","file");
        assertThat(all).containsEntry("status","matches").containsEntry("truncated",true);
        assertThat(all).doesNotContainKeys("fileCursor","sourceCursor","filtered");
        assertThat(all.get("rows")).isEqualTo(List.of(Map.of("path","z/Model.java"),
                Map.of("path","a/Model.java"),Map.of("path","Model.java")));
        assertThat(term).isEqualTo("Model.java");
        var suffix=ask("a/Model.java","fileMatch","indexed");
        assertThat(suffix.get("rows")).isEqualTo(List.of(Map.of("path","a/Model.java")));
        assertThat(term).isEqualTo("Model.java");
        var absent=ask("b/Model.java","fileMatch","indexed");
        assertThat(absent).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(absent.get("rows")).isEqualTo(List.of());
        var some=ask("Model.java","fileMatch","indexed","limit",1);
        assertThat(some.get("rows")).isEqualTo(List.of(Map.of("path","z/Model.java")));
        assertThat(some.get("next").toString()).contains("Narrow");
        var ranked=ask("Model.java","mode","description","minScore",1.0);
        assertThat(ranked).containsEntry("filtered",0).containsEntry("status","leads");
        var rows=ResponseJson.mapper().valueToTree(ranked.get("rows"));
        assertThat(rows.size()).isEqualTo(5);
        assertThat(rows.at("/0/path").asText()).isEqualTo("z/Model.java");
        assertThat(rows.at("/0/line").asInt()).isEqualTo(11);
        assertThat(rows.at("/0/artifactId").asText()).isEqualTo("method1");
        assertThat(rows.at("/0/precision").asText()).isEqualTo("ARTIFACT_RANGE");
        assertThat(rows.at("/0/confidence").asText()).isEqualTo("HEURISTIC");
        assertThat(rows.at("/0/rank").asInt()).isOne();
        assertThat(rows.at("/3/rank").asInt()).isEqualTo(4);
        assertThat(rows.at("/3/artifactId").asText()).isEqualTo("method4");
        assertThat(rows.at("/3/path").asText()).isEqualTo("z/Model.java");
        assertThat(rows.at("/3/score").asDouble()).isEqualTo(1.0);
        assertThat(rows.at("/4/path").asText()).isEqualTo("Model.java");
        assertThat(rows.at("/4/kind").asText()).isEqualTo("method");
    }

    @Test void responseBudgetPreservesIdentitiesAndReturnsNoPartialRow() throws Exception {
        publish();
        var refs=new ArrayList<ResolvedRef>();
        for (int i=1;i<=20;i++) refs.add(ref(i));
        result=ResolveSymbolOutcome.candidates(refs,0,generation,GenerationFreshnessState.CURRENT,List.of());
        var narrow=ask("submit","limit",20,"maxBytes",1024);
        var nrows=(List<?>)narrow.get("rows");
        assertThat(nrows.size()).isBetween(1,19);
        assertThat(narrow).containsEntry("status","ambiguous").containsEntry("truncated",true);
        assertThat(AgentLookup.size(narrow)).isLessThanOrEqualTo(1024);
        var wide=ask("submit","limit",20,"maxBytes",32768);
        var wrows=(List<?>)wide.get("rows");
        assertThat(wrows).hasSize(20);
        assertThat(wide).containsEntry("status","ambiguous").containsEntry("truncated",false);
        assertThat(wide.get("generation")).isEqualTo(narrow.get("generation"));
        assertThat(nrows).isEqualTo(wrows.subList(0,nrows.size()));
        assertThat(wrows.getFirst().toString()).contains("artifactId=a1,");
        assertThat(wrows.getLast().toString()).contains("artifactId=a20,");
        assertThat(ask("submit","limit",20,"maxBytes",1024)).isEqualTo(narrow);
        var defaults=ask("submit");
        assertThat(defaults.get("rows")).isEqualTo(wrows.subList(0,5));
        assertThat(defaults).containsEntry("truncated",true);
        var one=ask("submit","limit",1);
        assertThat(one).containsEntry("status","ambiguous").containsEntry("truncated",true);
        assertThat(one.get("rows")).isEqualTo(wrows.subList(0,1));
    }

    @Test void diagnosisDoesNotExposeArbitraryFailureText() throws Exception {
        publish();
        var broken=new AgentLookup(session,q -> {throw new IllegalStateException("plugin detail");},
                (query,ctrl) -> {throw new IllegalStateException("search detail");});
        var symbol=broken.lookup(Map.of("query","submit"));
        assertThat(symbol).containsEntry("mode","symbol").containsEntry("error","index_unavailable");
        assertThat(symbol.toString()).doesNotContain("plugin detail");
        var search=broken.lookup(Map.of("query","submit order"));
        assertThat(search).containsEntry("mode","description").containsEntry("error","index_unavailable");
        assertThat(search.toString()).doesNotContain("search detail");
        assertThat(broken.lookup(Map.of("query","Model.java"))).containsEntry("status","matches");
        assertThat(broken.lookup(Map.of("query","Model.java","fileMatch","indexed")))
                .containsEntry("mode","file").containsEntry("error","index_unavailable");
        page=new AgentNavigationResponse<>(generation,List.of(rank("x",0.45,1)),"",List.of(),false,0,null,List.of("query_bound.limit"));
        var partial=ask("submit order");
        assertThat(partial).containsEntry("truncated",true).containsEntry("status","leads");
        assertThat(partial.get("diagnostics")).isEqualTo(List.of("query_bound.limit"));
        assertThat(partial.get("next").toString()).contains("Narrow");
        var filtered=ask("submit order","minScore",0.46);
        assertThat(filtered).containsEntry("truncated",true).containsEntry("status","incomplete");
        assertThat(filtered).containsEntry("filtered",1);
        assertThat(filtered.get("rows")).isEqualTo(List.of());
    }

    @Test void ordinaryProfileRetainsOnlyBoundedMatchesAndLabelsClipping() throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var file=Files.writeString(root.resolve("A.java"),"needle\n".repeat(100000));
        var service=new io.effective.retrieval.core.runtime.source.SourceContentSearchService();
        var req=new io.effective.retrieval.core.runtime.source.SourceSearchRequest("needle",3,4096,0,200,null,null,null);
        var result=service.search(root,req);
        assertThat(result.total()).isEqualTo(100000);
        assertThat(result.hasMore()).isTrue();
        assertThat(result.returned()).isEqualTo(3);
        assertThat(result.hits().stream().map(h -> h.line())).containsExactly(1,2,3);
        assertThat(result.hits().stream().map(h -> h.path())).containsOnly("A.java");
        assertThat(result.followupHandles()).containsExactly("A.java:1","A.java:2","A.java:3");
        var profile=ask("needle","mode","literal","limit",3);
        assertThat(profile).containsEntry("mode","literal").containsEntry("truncated",true);
        assertThat(profile.get("scope")).isEqualTo("profile text");
        assertThat(profile).doesNotContainKeys("generation","sourceCursor","fileCursor");
        assertThat(((List<?>)profile.get("rows"))).hasSize(3);
        assertThat(profile.get("next").toString()).contains("Narrow");
        Files.writeString(file,"needle"+"x".repeat(3000));
        var small=ask("needle","mode","literal","maxBytes",1024);
        assertThat(small).containsEntry("error","increase_max_bytes");
        assertThat(small).doesNotContainKey("rows");
        var large=ask("needle","mode","literal","maxBytes",32768);
        var item=ResponseJson.mapper().valueToTree(large).at("/rows/0");
        assertThat(item.path("possiblyShortened").asBoolean()).isTrue();
        assertThat(item.path("path").asText()).isEqualTo("A.java");
        assertThat(item.path("line").asInt()).isOne();
        assertThat(item.path("column").asInt()).isOne();
        assertThat(item.path("snippet").asText()).startsWith("needle").endsWith("…");
        assertThat(item.path("snippet").asText().length()).isEqualTo(2049);
        assertThat(large).doesNotContainKey("generation");
        assertThat(calls).isZero();
    }

    @Test void profileBudgetCountsOnlySelectedFiles() throws Exception {
        var service=new io.effective.retrieval.core.runtime.source.SourceContentSearchService();
        var req=new io.effective.retrieval.core.runtime.source.SourceSearchRequest("needle");
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        Files.writeString(root.resolve("A.java"),"needle");
        Files.writeString(root.resolve("B.java"),"needle");
        Files.writeString(Files.createDirectory(root.resolve("target")).resolve("Other.java"),"needle".repeat(1000));
        var narrow=Assertions.assertThrows(IllegalArgumentException.class,() -> service.searchWithin(root,req,11));
        assertThat(narrow.getMessage()).isEqualTo("profile scan exceeds byte ceiling");
        var normal=service.searchWithin(root,req,1024);
        assertThat(normal.total()).isEqualTo(2);
        assertThat(normal.returned()).isEqualTo(2);
        assertThat(normal.followupHandles()).containsExactly("A.java:1","B.java:1");
        assertThat(normal.hasMore()).isFalse();
        assertThat(normal).isEqualTo(service.search(root,req));
        var scoped=ask("needle","mode","literal","sourceScope",".");
        assertThat(scoped).containsEntry("observed",2).containsEntry("truncated",false);
        assertThat(scoped.toString()).doesNotContain("Other.java");
        assertThat(ask("needle","mode","literal").get("rows")).isInstanceOf(List.class);
    }

    private Diagnostic diagnostic(String code) {
        return new Diagnostic(code,DiagnosticSeverity.INFO,"Advice",List.of(),null,List.of(),
                "Inspect source",generation,"resolver");
    }

    @Test void realNoMatchIsDistinctFromExhaustedBudget() throws Exception {
        publish();
        var none=diagnostic(ResolveDiagnosticCodes.NO_MATCH);
        result=ResolveSymbolOutcome.none(generation,GenerationFreshnessState.CURRENT,List.of(none));
        var plain=ask("p.Model#missing()", "mode","symbol");
        assertThat(plain).containsEntry("status","no_candidates").containsEntry("truncated",false);
        assertThat(plain.get("rows")).isEqualTo(List.of());
        assertThat(plain.get("diagnostics")).isEqualTo(List.of("resolve.no_match"));
        assertThat(plain.get("retry")).isEqualTo(Map.of("mode","literal","query","p.Model#missing()"));
        assertThat(plain).doesNotContainKeys("unique","selected");
        assertThat(term).isNull();
        assertThat(calls).isEqualTo(2);
        var budget=diagnostic(ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED);
        result=ResolveSymbolOutcome.none(generation,GenerationFreshnessState.CURRENT,List.of(none,budget));
        var partial=ask("p.Model#missing()", "mode","symbol");
        assertThat(partial).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(partial.get("diagnostics")).isEqualTo(List.of("resolve.no_match","resolve.candidate_scan_truncated"));
        assertThat(partial).doesNotContainKeys("retry","unique","selected");
        result=ResolveSymbolOutcome.unique(ref(1),generation,GenerationFreshnessState.CURRENT,List.of(budget));
        assertThat(ask("submit")).containsEntry("status","incomplete").containsEntry("truncated",true);
        result=ResolveSymbolOutcome.none(generation,GenerationFreshnessState.CURRENT,
                List.of(diagnostic(ResolveDiagnosticCodes.INDEX_UNAVAILABLE)));
        assertThat(ask("submit")).containsEntry("error","index_unavailable").doesNotContainKey("rows");
        for(var code:List.of("retrieval.not_indexed","retrieval.stale_generation","extraction.incomplete")) {
            page=new AgentNavigationResponse<>(generation,List.of(rank("unsafe",0.4,1)),"",List.of(),false,0,null,List.of(code));
            assertThat(ask("submit payment")).containsEntry("error","index_unavailable")
                    .doesNotContainKeys("rows","retry","generation");
        }
    }

    @Test void retryIsAnExplicitChoiceAndNeverIssuedByTheServer() throws Exception {
        var repair=ask("needle","sourceScope","src");
        assertThat(repair).containsEntry("status","error").containsEntry("error","invalid_request");
        assertThat(repair.get("retry")).isEqualTo(Map.of("mode","literal","sourceScope","src","query","needle"));
        assertThat(repair).doesNotContainKeys("rows","observed");
        assertThat(ask("secret","sourceScope","src","root","/foreign")).doesNotContainKey("retry");
        assertThat(ask("needle","sourceScope","../wrong")).doesNotContainKey("retry");
        assertThat(ask("needle","mode","symbol","sourceScope","src")).doesNotContainKey("retry");
        assertThat(ask("needle","sourceScope","src","maxBytes",50)).doesNotContainKey("retry");
        assertThat(ask("needle","sourceScope","src","limit",2)).doesNotContainKey("retry");
        assertThat(ask("needle","sourceScope",null)).doesNotContainKey("retry");
        assertThat(ask("x".repeat(1025),"sourceScope","src")).doesNotContainKey("retry");
        assertThat(ask("雪".repeat(900),"sourceScope","src")).doesNotContainKey("retry");
        assertThat(calls).isZero();
        assertThat(request).isNull();
        assertThat(term).isNull();
        Files.writeString(root.resolve("MyModel.java"),"needle");
        var files=ask("Model.java","fileMatch","exact");
        assertThat(files).containsEntry("status","no_candidates").containsEntry("observed",0);
        assertThat(files.get("retry")).isEqualTo(Map.of("mode","file","query","Model.java","fileMatch","partial"));
        var partial=ask("Model.java","mode","file","fileMatch","partial");
        assertThat(partial).containsEntry("status","matches").containsEntry("observed",1);
        assertThat(partial).doesNotContainKey("retry");
        assertThat(ask("abc","fileMatch","partial")).doesNotContainKey("retry");
        var longPage=ask("雪".repeat(340),"fileMatch","exact","maxBytes",1024);
        assertThat(longPage).doesNotContainKey("retry");
        assertThat(AgentLookup.size(longPage)).isLessThanOrEqualTo(1024);
        assertThat(ask("Test.JAVA")).containsEntry("mode","file");
        assertThat(ask("a\u2028b")).containsEntry("error","invalid_request");
        assertThat(ask("q\u2029x")).containsEntry("error","invalid_request");
        assertThat(ask("x\u0085y")).containsEntry("error","invalid_request");
    }

    @Test void shortPrefixAtProfileByteCapIsNeverComplete() throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        int cap=io.effective.retrieval.core.runtime.source.SourceSearchRequest.PER_FILE_BYTE_CAP;
        String prefix="x".repeat(cap-7)+"\nneedle";
        var path=Files.writeString(root.resolve("Huge.java"),prefix+" is part of a longer line\noutside");
        var partial=ask("needle","mode","literal");
        assertThat(partial).containsEntry("status","matches").containsEntry("truncated",true);
        assertThat(partial.get("diagnostics").toString()).contains("profile_input_incomplete");
        var row=ResponseJson.mapper().valueToTree(partial).at("/rows/0");
        assertThat(row.path("line").asInt()).isEqualTo(2);
        assertThat(row.path("snippet").asText()).isEqualTo("needle");
        assertThat(row.path("possiblyShortened").asBoolean()).isTrue();
        var outside=ask("outside","mode","literal");
        assertThat(outside).containsEntry("status","incomplete").containsEntry("truncated",true);
        assertThat(outside.get("rows")).isEqualTo(List.of());
        assertThat(outside).doesNotContainKey("retry");
        Files.writeString(root.resolve("Small.java"),"needle\n");
        var both=ask("needle","mode","literal");
        var all=ResponseJson.mapper().valueToTree(both).get("rows");
        assertThat(all.size()).isEqualTo(2);
        assertThat(all.at("/0/possiblyShortened").asBoolean()).isTrue();
        assertThat(all.at("/1/possiblyShortened").asBoolean(true)).isFalse();
        Files.writeString(path,prefix);
        var complete=ask("needle","mode","literal");
        assertThat(complete).containsEntry("status","matches").containsEntry("truncated",false);
        assertThat(complete.get("diagnostics").toString()).doesNotContain("profile_input_incomplete");
        assertThat(ResponseJson.mapper().valueToTree(complete).at("/rows/0/possiblyShortened").asBoolean(true)).isFalse();
        Files.writeString(path,"needle\u0000");
        var binary=ask("needle","mode","literal");
        assertThat(binary).containsEntry("truncated",true);
        assertThat(binary.get("diagnostics").toString()).contains("profile_input_incomplete");
        assertThat(((List<?>)binary.get("rows"))).hasSize(1);
        assertThat(binary.toString()).doesNotContain("Huge.java");
        assertThat(calls).isZero();
    }
}
