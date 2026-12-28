package io.effective.retrieval.core.runtime.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static io.effective.retrieval.core.runtime.service.IndexedCallRoute.*;

class IndexedCallRouteTest {
    final IndexedCallRoute route=new IndexedCallRoute();
    final List<String> goals=List.of("A","B");
    final List<String> visited=new ArrayList<>();
    final Map<String,List<Site>> graph=new HashMap<>();
    int line=0;
    void edge(String from,String to) {
        graph.computeIfAbsent(from,k->new ArrayList<>()).add(
                new Site(from,to,"proof"+line,line%2==0?"EXACT":"INFERRED","F.java",++line,3));
    }
    Map<String,Object> run() {
        return route.search("g","S",goals,id->{
            visited.add(id);
            return graph.getOrDefault(id,List.of());
        });
    }
    void undecided(Map<String,Object> data,String limit) {
        assertThat(data).containsEntry("status","incomplete");
        assertThat(data).doesNotContainKeys("winner","path","distance");
        assertThat(data).containsEntry("generation","g");
        assertThat(data).containsEntry("sourceComplete",false);
        assertThat(data.get("limits").toString()).contains(limit);
        assertThat(AgentLookup.size(data)).isLessThanOrEqualTo(32768);
    }
    @Test void shortestProofReferencesTheObservedSites() {
        edge("S","X");
        edge("S","Y");
        edge("X","Z");
        edge("Y","S");
        edge("Z","A");
        edge("A","B");
        var answer=run();
        assertThat(answer).containsEntry("path",List.of(0,2,4));
        assertThat(answer).containsEntry("winner","A");
        assertThat(answer).containsEntry("distance",3);
        assertThat(answer).containsEntry("status","unique");
        assertThat(answer).containsEntry("truncated",false);
        assertThat(visited).containsExactly("S","X","Y","Z");
        var sites=(List<?>)answer.get("observations");
        assertThat(sites).hasSize(5);
        assertThat(((Map<?,?>)sites.get(1)).get("confidence")).isEqualTo("INFERRED");
        assertThat(((Map<?,?>)sites.get(4)).get("proof")).isEqualTo("proof4");
        assertThat(((Map<?,?>)sites.get(4)).get("ordinal")).isEqualTo(4);
    }
    @Test void sameGoalTwoPrefixes() {
        edge("S","X");
        edge("S","Y");
        edge("X","Z");
        edge("Y","Z");
        edge("Z","B");
        var answer=run();
        assertThat(answer).containsEntry("distance",3);
        assertThat(answer).containsEntry("status","tied");
        assertThat(answer).doesNotContainKeys("winner","path");
        assertThat(visited).containsExactly("S","X","Y","Z");
    }
    @Test void cyclicBoundedAbsence() {
        edge("S","X");
        edge("X","Y");
        edge("Y","Z");
        edge("Y","X");
        edge("Z","A");
        var answer=run();
        assertThat(answer).containsEntry("status","absent");
        assertThat(answer).doesNotContainKeys("winner","path","distance");
        assertThat(visited).containsExactly("S","X","Y");
        assertThat((List<?>)answer.get("observations")).hasSize(4);
    }
    @Test void competingGoalOnLastParent() {
        edge("S","Y");
        edge("S","X");
        edge("X","A");
        edge("Y","B");
        var answer=run();
        assertThat(visited).containsExactly("S","X","Y");
        assertThat(answer).containsEntry("status","tied");
        assertThat(answer).containsEntry("distance",2);
        assertThat(answer).doesNotContainKeys("winner","path");
    }
    @Test void unverifiedSecondParentHidesFirstWinner() {
        edge("S","X");
        edge("S","Y");
        edge("X","A");
        var answer=route.search("g","S",goals,id->{
            if (id.equals("Y")) return route.stop("unverified_call");
            return graph.get(id);
        });
        undecided(answer,"unverified_call");
        assertThat((List<?>)answer.get("observations")).hasSize(3);
    }
    @Test void callerLimitBeforeUnseenCompetitor() {
        for(int i=0;i<64;i++) edge("S","C"+i);
        edge("C0","A");
        edge("C9","B");
        var answer=run();
        undecided(answer,"method_limit");
        assertThat(visited).hasSize(64).doesNotContain("C9");
        assertThat(answer).containsEntry("truncated",true);
        assertThat((List<?>)answer.get("observations")).hasSize(65);
    }
    @Test void workLimitCountsEveryRelation() {
        for(int i=0;i<4096;i++) assertThat(route.visit()).isTrue();
        assertThat(route.visit()).isFalse();
        var answer=run();
        undecided(answer,"edge_limit");
        assertThat(answer).containsEntry("truncated",true);
    }
    @Test void witnessLimitIsAtomicForLastCaller() {
        edge("S","X");
        edge("S","Y");
        edge("X","A");
        for(int i=0;i<125;i++) edge("Y","Z");
        edge("Y","B");
        var answer=run();
        undecided(answer,"site_limit");
        assertThat((List<?>)answer.get("observations")).hasSize(3);
        assertThat(answer).containsEntry("truncated",true);
    }
    @Test void noOrdinaryFirstPageShortcut() {
        for(int i=0;i<70;i++) edge("S","Other"+i);
        edge("S","B");
        var answer=run();
        assertThat(answer).containsEntry("winner","B");
        assertThat(answer).containsEntry("distance",1);
        assertThat(answer).containsEntry("path",List.of(70));
        assertThat(visited).containsExactly("S");
    }
    @Test void allRowsAtTheSiteLimitCanFit() {
        for(int i=0;i<127;i++) edge("S","X");
        edge("S","A");
        var answer=run();
        assertThat(answer).containsEntry("winner","A");
        assertThat((List<?>)answer.get("observations")).hasSize(128);
        assertThat(answer).containsEntry("path",List.of(127));
    }
    @Test void multibyteBudgetDropsDecisionsAndOnlyWholeRows() {
        edge("S","A");
        for(int i=0;i<80;i++) edge("S","日".repeat(300)+i);
        var answer=run();
        undecided(answer,"bytes");
        assertThat(answer).containsEntry("truncated",true);
        var rows=(List<?>)answer.get("observations");
        assertThat(rows.size()).isBetween(1,80);
        for(int i=0;i<rows.size();i++) {
            var row=(Map<?,?>)rows.get(i);
            assertThat(row.get("ordinal")).isEqualTo(i);
            assertThat(row.get("line")).isEqualTo(i+1);
            assertThat(row.get("column")).isEqualTo(3);
            assertThat(row.get("proof")).isEqualTo("proof"+i);
        }
    }
    @Test void responseLimitWhenEvenHeaderIsTooLarge() {
        var answer=route.search("g".repeat(32768),"S",goals,x->List.of());
        assertThat(answer).containsEntry("error","response_limit");
        assertThat(answer).doesNotContainKeys("path","distance","winner","observations","generation");
    }
    @Test void neverDeliverAConflictedSite() {
        edge("S","X");
        edge("S","Y");
        edge("X","A");
        graph.put("Y",List.of(new Site("Y","B","other","EXACT","F.java",3,3)));
        var answer=run();
        undecided(answer,"site_conflict");
        assertThat((List<?>)answer.get("observations")).hasSize(2);
        assertThat(answer.toString()).doesNotContain("proof2","other");
    }
    @Test void unsupportedWithinCallerDropsItsEntireAdjacency() {
        edge("S","A");
        graph.get("S").add(new Site("S","B","bad","HEURISTIC","F.java",40,20));
        var answer=run();
        undecided(answer,"unverified_call");
        assertThat((List<?>)answer.get("observations")).isEmpty();
    }
    @Test void neverTurnReaderFailureIntoAbsence() {
        assertThatThrownBy(()->route.search("g","S",goals,id->{throw new IllegalArgumentException();}))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
