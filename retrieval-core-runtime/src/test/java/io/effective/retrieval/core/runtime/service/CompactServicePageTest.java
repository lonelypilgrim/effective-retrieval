package io.effective.retrieval.core.runtime.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class CompactServicePageTest {
    private ServicePage fixture(int size) {
        var page=new ServicePage("/x","GET",false,"g");
        var method=page.location("p/Web.java",1,"id","handler","name","list");
        page.data.put("handler",method);
        for(int n=1;n<=2;n++) {
            var impl=page.location("p/"+"x".repeat(size)+".java",n,"name","work","id","i");
            var call=page.location("p/Web.java",n+2,"confidence","EXACT","column",5);
            page.candidates.add(new LinkedHashMap<>(Map.of("call",call,"implementation",impl,
                    "service",method,"dispatch","unknown","paths",List.of())));
        }
        return page;
    }
    @Test void fitCompleteBranchesOnly() {
        var page=fixture(18000);
        var result=page.finish("candidates",Map.of("compact",true));
        assertThat(result).containsEntry("compact",true).containsEntry("status","candidates");
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
        assertThat(page.limits).containsExactly("bytes");
        assertThat(page.candidates).hasSize(1);
        assertThat(page.candidates.getFirst().keySet())
                .containsExactly("call","dispatch","implementation","paths","service");
        assertThat(page.candidates.getFirst().get("paths")).isEqualTo(List.of());
        assertThat(page.candidates.getFirst()).containsKeys("service","call","implementation","paths");
        assertThat(page.candidates.getFirst().get("call").toString()).contains("line=3");
    }
    @Test void oversizeSingleCandidateHasNoEvidence() {
        var result=fixture(34000).finish("candidates",Map.of("compact",true));
        assertThat(result).containsEntry("error","response_limit");
        assertThat(result).doesNotContainKeys("candidates","handler","compact","methodChains");
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
    }
    @Test void compactTrimSummarizesOnlyTheRetainedBranch() {
        var page=fixture(18000);
        var repo=page.location("p/Store.java",2);
        var entity=page.location("p/Item.java",3);
        var table=page.location("p/Item.java",2,"id","db.table:catalog=@missing;schema=@missing;table=u:ITEMS");
        for(int i=0;i<2;i++) {
            var op=page.location("p/Work.java",11,"name",i==0?"keep":"drop","kind","stored_call");
            page.candidates.get(i).put("paths",List.of(Map.of("table",table,"operation",op,
                    "repository",repo,"entity",entity,"execution","unknown","dispatch","unknown")));
        }
        var result=page.finish("candidates",Map.of("compact",true));
        assertThat(page.limits).containsExactly("bytes");
        assertThat(page.candidates).hasSize(1);
        assertThat(result.get("handler")).isEqualTo(Map.of("line",1,"path","p/Web.java","name","list"));
        var paths=(List<?>)page.candidates.getFirst().get("paths");
        assertThat(paths).hasSize(1);
        var entry=(Map<?,?>)paths.getFirst();
        assertThat(new ArrayList<Object>(entry.keySet()))
                .containsExactly("dispatch","entity","execution","operation","repository","table");
        assertThat(entry.get("repository")).isEqualTo(repo);
        assertThat(entry.get("entity")).isEqualTo(entity);
        assertThat(entry.get("execution")).isEqualTo("unknown");
        assertThat(result.get("methodChains")).isEqualTo(List.of(Map.of("handler","list","service","work",
                "operation","keep","table","ITEMS","candidate",0,"path",0,
                "operationKind","stored_call","serviceCall","stored_call")));
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
    }
    private Map<String,Object> padded(int size) {
        var page=fixture(0);
        var paths=new ArrayList<Map<String,Object>>();
        var op=page.location("p/Work.java",11,"name","save","kind","stored_call","methodResolution","must");
        var table=page.location("p/Row.java",2,"id","db.table:catalog=@missing;schema=@missing;table=u:ITEMS");
        paths.add(Map.of("table",table,"operation",op));
        page.candidates.getFirst().put("paths",paths);
        page.data.put("padding","x".repeat(size));
        return page.finish("candidates",Map.of("verification","strict"));
    }
    @Test void neverEvictEvidenceForMethodNames() {
        var minimal=padded(0);
        assertThat(minimal).containsKey("methodChains");
        var original=new LinkedHashMap<>(minimal);
        original.remove("methodChains");
        int bytes=AgentLookup.size(original);
        for(int cap:List.of(6143,6144,32767,32768)) {
            var full=padded(cap-bytes);
            assertThat(full).doesNotContainKey("methodChains");
            assertThat(AgentLookup.size(full)).isEqualTo(cap);
            assertThat(full.get("candidates")).isEqualTo(original.get("candidates"));
            assertThat(full).containsEntry("verification","strict");
            assertThat(full.get("limits")).isEqualTo(Set.of());
        }
    }
}
