package io.effective.retrieval.core.runtime.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.effective.retrieval.core.runtime.service.BehaviorSnapshotTest.*;
import static io.effective.retrieval.core.runtime.service.LocalEmbeddings.hash;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.BehaviorSnapshot.Entry;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.*;
import io.effective.retrieval.core.runtime.service.BehaviorSearch.Request;

class BehaviorSearchTest {
    final Vector direction=vector(1,0);
    String binding="cache";
    final String path="src/demo/A.java";
    String text="class A {\n void fn() {\n  return;\n }\n}";
    final List<Document> docs=new ArrayList<>();
    final List<Entry> entries=new ArrayList<>();
    void row(String method,float score) {
        String id="java.method:demo.A#"+method;
        var doc=new Document(id,path,2,4,"prepared text","signature");
        docs.add(doc);
        float[] values=new float[1024];
        values[0]=score;
        values[1]=(float)Math.sqrt(1.0-score*score);
        entries.add(new Entry(hash(id),hash("full"),hash("alternative"),5,false,5,new Vector(5,values)));
    }
    BehaviorIndex.Page page() {
        var tree=new ReferenceTree("gen","pin",Map.of(path,text));
        var input=new Inventory(docs,List.of());
        var state=snapshot(entries.toArray(Entry[]::new));
        return new BehaviorIndex.Page(tree,input,state,binding,()->{});
    }
    Map<String,Object> results(Map<String,Object> extras) {
        var args=new HashMap<>(extras);
        args.putIfAbsent("query","read invoices");
        return BehaviorSearch.render(page(),Request.parse(args),direction,null);
    }
    @SuppressWarnings("unchecked")
    List<Map<String,Object>> rows(Map<String,Object> page) {
        return (List<Map<String,Object>>)page.get("rows");
    }
    void bad(Map<String,Object> args) {
        var error=assertThrows(Failure.class,()->Request.parse(args));
        assertThat(error.getMessage()).isEqualTo("invalid_request");
    }
    void stale(Map<String,Object> args) {
        var error=assertThrows(Failure.class,()->results(args));
        assertThat(error.getMessage()).isEqualTo("stale");
    }
    @Test void defaultAndFullBounds() {
        var simple=Request.parse(Map.of("query","Find closes"));
        assertThat(simple.query()).isEqualTo("Find closes");
        assertThat(simple.maxBytes()).isEqualTo(4096);
        assertThat(simple.limit()).isEqualTo(5);
        assertThat(simple.cutoff()).isNull();
        assertThat(simple.family()).isNull();
        assertThat(simple.cursor()).isNull();
        var full=Request.parse(Map.of("query","界".repeat(1024),"family","1".repeat(32),
                "semanticCursor","c".repeat(32),"maxBytes",32768,"limit",1,"cutoff",-1.0));
        assertThat(full.query()).hasSize(1024);
        assertThat(full.maxBytes()).isEqualTo(32768);
        assertThat(full.limit()).isOne();
        assertThat(full.cutoff()).isEqualTo(-1);
        assertThat(full.family()).isEqualTo("1".repeat(32));
        assertThat(full.cursor()).isEqualTo("c".repeat(32));
        assertThat(full.toString()).doesNotContain("界");
    }
    @Test void strictRequestTypes() {
        bad(Map.of());
        for(Object query:List.of(""," "," spaced","spaced ","x\ty","x\ny","a\u202eb","x".repeat(1025),"\ud800",false,1,List.of()))
            bad(Map.of("query",query));
        for(String unknown:List.of("profile","path","command","mode","grant","limitItems","partial","sourceScope"))
            bad(Map.of("query","a",unknown,"a"));
        for(Object invalid:List.of(-1,0,6,true,1.0,"5",List.of()))
            bad(Map.of("query","a","limit",invalid));
        for(Object invalid:List.of(1023,32769,1024.0,0,true,"16384"))
            bad(Map.of("query","a","maxBytes",invalid));
        for(Object invalid:List.of(-1.01,1.01,true,"0",Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY))
            bad(Map.of("query","a","cutoff",invalid));
        for(var field:List.of("family","semanticCursor")) {
            for(Object invalid:List.of("",false,"0".repeat(31),"f".repeat(33),"F".repeat(32),1))
                bad(Map.of("query","a",field,invalid));
        }
        for(String field:List.of("family","semanticCursor","cutoff","query","maxBytes","limit")) {
            var args=new HashMap<String,Object>();
            args.put("query","q");
            args.put(field,null);
            bad(args);
        }
    }
    @Test void inclusiveThresholdTieOrderAndUntrustedSource() {
        row("low()",-.5f);
        row("beta()",.5f);
        row("alpha()",.5f);
        row("middle()",0);
        var result=results(Map.of("cutoff",.5));
        assertThat(result).containsEntry("order","dot_desc_id_asc").containsEntry("cutoffInclusive",.5);
        assertThat(result).containsEntry("confidence","HEURISTIC").containsEntry("mode","semantic");
        assertThat(result).containsEntry("filtered",2).containsEntry("status","candidates");
        assertThat(result).containsEntry("truncated",false).doesNotContainKey("semanticCursor");
        assertThat(result).containsEntry("untrusted",true);
        assertThat(rows(result)).hasSize(2);
        var best=rows(result).getFirst();
        assertThat(best).containsEntry("id","java.method:demo.A#alpha()");
        assertThat(best).containsEntry("path",path).containsEntry("start",2).containsEntry("end",4);
        assertThat(best).containsEntry("score",.5).containsEntry("clipped",true);
        assertThat(best.get("preview").toString()).contains("void fn").doesNotContain("prepared text","signature","return");
        assertThat(best).doesNotContainKeys("sourceRef","family");
        assertThat(rows(result).getLast().get("id").toString()).endsWith("beta()");
        var empty=results(Map.of("cutoff",1));
        assertThat(rows(empty)).isEmpty();
        assertThat(empty).containsEntry("status","no_candidates").containsEntry("filtered",4);
        assertThat(rows(results(Map.of()))).hasSize(4);
        assertThat(rows(results(Map.of("cutoff",0)))).hasSize(3);
    }
    @Test void neverRankOmissions() {
        row("omitted()",1);
        row("other()",.2f);
        var first=entries.getFirst();
        entries.set(0,new Entry(first.key(),first.full(),first.alternative(),9000,false,9000,null));
        var result=results(Map.of());
        assertThat(result).containsEntry("eligible",2).containsEntry("indexed",1);
        assertThat(result).containsEntry("omitted",1).containsEntry("complete",false);
        assertThat(rows(result)).hasSize(1);
        assertThat(rows(result).getFirst().get("id").toString()).endsWith("other()");
    }
    @Test void limitToTwentyAndTraverseFiveAtATime() {
        for(int i=0;i<24;i++) row("method"+i+"()",1f-i*.01f);
        var page=results(Map.of());
        var seen=new LinkedHashSet<>();
        int number=0;
        while(true) {
            assertThat(page).containsEntry("candidateCapReached",true);
            assertThat(page).containsEntry("candidateLimit",20).containsEntry("truncated",true);
            assertThat(rows(page)).hasSize(5);
            for(var row:rows(page)) {
                assertThat(seen.add(row.get("id"))).isTrue();
                assertThat(row.get("id").toString()).endsWith("method"+number+++"()");
            }
            assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(4096);
            if(!page.containsKey("semanticCursor")) break;
            page=results(Map.of("semanticCursor",page.get("semanticCursor")));
        }
        assertThat(seen).hasSize(20);
        assertThat(seen).doesNotContain("java.method:demo.A#method20()");
    }
    @Test void groupThenPageOverloadsWithinTopTwenty() {
        row("same(long)",.75f);
        row("same(String)",.6f);
        row("other()",.9f);
        row("same(int)",1f);
        row("same()",.3f);
        var first=results(Map.of("limit",2));
        assertThat(rows(first)).hasSize(2);
        var family=rows(first).getFirst();
        assertThat(family.get("id").toString()).endsWith("same(int)");
        assertThat(family).containsEntry("overloads",4);
        String handle=family.get("family").toString();
        assertThat(handle).matches("[a-f0-9]{32}");
        assertThat(rows(first).getLast()).doesNotContainKey("family");
        assertThat(first).doesNotContainKey("semanticCursor");
        var expanded=results(Map.of("limit",2,"family",handle));
        assertThat(rows(expanded)).hasSize(2);
        assertThat(rows(expanded).getFirst()).doesNotContainKey("family");
        assertThat(rows(expanded).getLast().get("id").toString()).endsWith("same(long)");
        var cursor=expanded.get("semanticCursor");
        var next=results(Map.of("limit",2,"family",handle,"semanticCursor",cursor));
        assertThat(rows(next)).hasSize(2);
        assertThat(rows(next).getFirst().get("id").toString()).endsWith("same(String)");
        assertThat(rows(next).getLast().get("id").toString()).endsWith("same()");
        assertThat(next).doesNotContainKey("semanticCursor");
        stale(Map.of("limit",2,"semanticCursor",cursor));
        stale(Map.of("limit",3,"family",handle));
        stale(Map.of("limit",2,"family","a".repeat(32)));
        stale(Map.of("limit",2,"family",handle,"cutoff",.01));
        binding="new-grant";
        stale(Map.of("limit",2,"family",handle));
    }
    @Test void continuationBindsBudgetQuestionAndScores() {
        row("a()",.75f);
        row("b()",.5f);
        var initial=results(Map.of("limit",1));
        var cursor=initial.get("semanticCursor");
        assertThat(cursor.toString()).matches("[a-f0-9]{32}");
        assertThat(results(Map.of("limit",1))).isEqualTo(initial);
        stale(Map.of("limit",1,"semanticCursor",cursor,"query","different"));
        stale(Map.of("limit",1,"semanticCursor",cursor,"maxBytes",2048));
        stale(Map.of("limit",1,"semanticCursor","e".repeat(32)));
        row("c()",1);
        stale(Map.of("limit",1,"semanticCursor",cursor));
    }
    @Test void budgetIncludesMultibytePreviewAndContinuation() {
        text="class A {\n"+"界".repeat(500)+"\n}\n\n";
        for(int i=0;i<6;i++) row("f"+i+"()",.7f);
        var page=results(Map.of("maxBytes",1600));
        assertThat(rows(page)).hasSizeBetween(1,2);
        assertThat(rows(page).getFirst().get("preview").toString()).hasSize(112);
        assertThat(page).containsEntry("truncated",true).containsKey("semanticCursor");
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(1600);
        var page2=results(Map.of("maxBytes",1600,"semanticCursor",page.get("semanticCursor")));
        assertThat(rows(page2).getFirst()).isNotEqualTo(rows(page).getFirst());
    }
    @Test void failRatherThanSkipAnOversizedFirstRow() {
        row("longName"+"z".repeat(1000)+"()",1);
        row("small()",.5f);
        var error=assertThrows(Failure.class,()->results(Map.of("maxBytes",1024)));
        assertThat(error.getMessage()).isEqualTo("response_limit");
        assertThat(rows(results(Map.of("maxBytes",32768)))).hasSize(2);
    }
}
