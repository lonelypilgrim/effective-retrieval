package io.effective.retrieval.core.runtime.service;

import java.util.*;
import io.effective.retrieval.core.runtime.recommendtests.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentNavigationTest {
    private final AgentReferences refs=new AgentReferences(null,null,true,true,()->1);
    private final ReferenceTree tree=new ReferenceTree("g","pin",Map.of(),2);
    private final AgentReferences.Pending pending=refs.new Pending();

    private NavigationPage page(Map<String,Object> request) {
        return new NavigationPage(request,tree,pending,true);
    }
    private RecommendTestsResult leads(String graph,String artifacts,List<RecommendedTest> list,boolean truncated) {
        return new RecommendTestsResult("ok","",List.of("java.method:p.A#save()"),List.of(),list,List.of(),
                Map.of(),list.size(),Map.of(),truncated,truncated?1:0,false,0,null,"static",artifacts,graph,null,List.of());
    }
    private RecommendedTest lead(String id) {
        return new RecommendedTest(id,"Test","method","method",Tier.CLASS_NAMING,"HEURISTIC",
                List.of(),"Test.java","module","unsafe command","hint");
    }
    @Test void staleRecommendationEnvelopeFailsEvenWhenEmpty() {
        for(String[] ids:new String[][]{{"old","g"},{"g","old"},{"a","a"},{null,"g"},{"g",null}}) {
            var data=leads(ids[0],ids[1],List.of(),false);
            var page=page(Map.of());
            page.add(()->Map.of("site",7));
            assertThrows(IllegalArgumentException.class,()->page.finish("verified","paths",data,0));
            assertThat(refs.size()).isZero();
        }
    }
    @Test void suggestionsDoNotOccupyVerifiedSpace() {
        var longName=lead("あ".repeat(1024));
        var suggestions=leads("g","g",List.of(longName),false);
        var page=page(Map.of("maxBytes",1024));
        page.add(()->Map.of("site",7));
        page.add(()->Map.of("site",9));
        var result=page.finish("verified","paths",suggestions,3);
        assertThat(result).containsEntry("paths",List.of(Map.of("site",7),Map.of("site",9)));
        assertThat(result).containsEntry("suggestions",List.of());
        assertThat(result).containsEntry("suggestionsTruncated",true);
        assertThat(result).containsEntry("truncated",false);
        assertThat(result).containsEntry("unresolvedCount",3);
        assertThat(result).containsEntry("excludedSourceTexts",2);
        assertThat(result.toString()).doesNotContain("あ","unsafe command","hint","sourceRef");
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(1024);
    }
    @Test void namingLeadsCannotAuthorizeAPathOrCommand() {
        var data=leads("g","g",List.of(lead("a"),lead("b")),false);
        var page=page(Map.of());
        var result=page.finish("no_sites","paths",data,0);
        assertThat(result).containsEntry("status","no_sites");
        assertThat(result).containsEntry("paths",List.of());
        assertThat(result).containsEntry("suggestionsTruncated",false);
        assertThat(result).containsEntry("suggestions",List.of(Map.of("id","a","tier","class-naming"),
                Map.of("id","b","tier","class-naming")));
        assertThat(result).containsEntry("execution","unknown");
        assertThat(result).containsEntry("coverage","open");
        assertThat(result).doesNotContainKeys("target","cursor");
        assertThat(result.toString()).doesNotContain("unsafe command","sourceRole","sourceRef");
        var omitted=leads("g","g",List.of(lead("a")),true);
        var partial=page(Map.of()).finish("no_sites","paths",omitted,0);
        assertThat(partial).containsEntry("suggestionsTruncated",true);
        assertThat(partial).containsEntry("truncated",false);
        var six=leads("g","g",List.of(lead("a"),lead("b"),lead("c"),lead("d"),lead("e"),lead("f")),false);
        var capped=page(Map.of()).finish("no_sites","paths",six,0);
        assertThat(capped).containsEntry("suggestionsTruncated",true);
        assertThat((List<?>)capped.get("suggestions")).hasSize(5);
        assertThat(capped.toString()).doesNotContain("id=f");
    }
    @Test void oversizedRowsRollbackAllNestedGrants() {
        var page=page(Map.of("maxBytes",1024));
        page.add(()->{
            var row=new HashMap<String,Object>();
            pending.attach(row,new AgentReferences.Anchor("A.java",1,"test","test-1",1));
            return row;
        });
        page.add(()->{
            var row=new HashMap<String,Object>();
            var inner=new HashMap<String,Object>();
            pending.attach(row,new AgentReferences.Anchor("B.java",1,"test","test-2",1));
            pending.attach(inner,new AgentReferences.Anchor("C.java",1,"call","m",1));
            row.put("nested",inner);
            row.put("snippet","z".repeat(2000));
            return row;
        });
        var first=page.answer("verified","paths");
        assertThat(first).containsEntry("truncated",true);
        assertThat(first).containsKey("cursor");
        assertThat(first.toString()).doesNotContain("nested","snippet");
        assertThat((List<?>)first.get("paths")).hasSize(1);
        assertThat(pending.mark()).isOne();
        assertThat(refs.size()).isZero();
        var only=page(Map.of("maxBytes",1024));
        only.add(()->Map.of("name","文".repeat(500)));
        var error=only.answer("verified","rows");
        assertThat(error).containsEntry("error","increase_max_bytes");
        assertThat(error).doesNotContainKeys("cursor","sourceRef","rows");
        assertThat(pending.mark()).isOne();
    }
    @Test void capOverflowAndBoundContinuation() {
        var page=page(Map.of("limit",20));
        for(int i=0;i<512;i++) {
            int line=i+1;
            page.add(()->Map.of("line",line));
        }
        assertThrows(IllegalArgumentException.class,()->page.add(Map::of));
        var result=page.answer("verified","rows");
        assertThat(result).containsEntry("truncated",true);
        assertThat((List<?>)result.get("rows")).hasSize(20);
        String token=(String)result.get("cursor");
        assertThat(token).startsWith("20.");
        var request=Map.<String,Object>of("limit",20,"cursor",token);
        var other=new NavigationPage(request,tree,pending,false);
        var drift=new NavigationPage(request,new ReferenceTree("g","other",Map.of()),pending,true);
        for(int i=0;i<30;i++) {
            other.add(Map::of);
            drift.add(Map::of);
        }
        assertThat(other.answer("verified","rows")).containsEntry("error","invalid_cursor");
        assertThat(drift.answer("verified","rows")).containsEntry("error","invalid_cursor");
        assertThat(page(request).answer("no_sites","paths")).containsEntry("error","invalid_cursor");
        assertThat(page(Map.of("cursor","bogus")).answer("no_sites","rows")).containsEntry("error","invalid_cursor");
    }
    @Test void validationKeepsTestAndMethodSelectorsSeparate() {
        assertThat(AgentNavigation.valid(Map.of("name","save"),true)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("name","save"),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save"),true)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save"),false)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("test","save","name","x"),false)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("test","save","owner","a"),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("fileRef","a".repeat(32),"name","x"),false)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("fileRef","a".repeat(32),"name","x"),true)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("fileRef","A".repeat(32),"name","x"),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("fileRef",2,"test","x"),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save","limit",20),false)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("test","save","cursor",""),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save","maxBytes",32768),false)).isTrue();
        assertThat(AgentNavigation.valid(Map.of("test","save","maxBytes",32769),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save","limit",21),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("test","save","scope","production"),false)).isFalse();
        assertThat(AgentNavigation.valid(Map.of("name","save","scope","tests"),true)).isFalse();
    }
    @Test void unsupportedProofCannotReturnEarlierDeclarations() {
        var before=page(Map.of());
        before.add(()->{throw new AssertionError("unusable partial page");});
        var refused=before.unsupported();
        assertThat(refused).containsEntry("status","unsupported_proof");
        assertThat(refused).containsEntry("rows",List.of());
        assertThat(refused).doesNotContainKeys("cursor","target","error");
        assertThat(refused).containsEntry("truncated",false);
        assertThat(pending.mark()).isZero();
        var replay=page(Map.of("cursor","1."+"0".repeat(32)));
        replay.add(()->Map.of("stub",true));
        assertThat(replay.unsupported()).containsEntry("error","invalid_cursor");
    }
}
