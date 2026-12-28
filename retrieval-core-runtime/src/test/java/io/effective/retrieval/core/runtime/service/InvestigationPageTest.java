package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class InvestigationPageTest {
    private static final Map<String,Object> FLAGS=Map.of("investigation",true,"verification","strict");

    private ServicePage page(String name) {
        var page=new ServicePage("/x","GET",false,"gen");
        var handler=page.location("p/Web.java",7,"name","handle","id","web");
        page.data.put("handler",handler);
        var site=page.location("p/S.java",3,"name",name,"id","svc");
        var call=page.location("p/Web.java",9,"column",4,"confidence","INFERRED");
        var op=page.location("p/S.java",5,"name","store","kind","source_observation","methodResolution","unresolved");
        var table=page.location("p/E.java",6,"id","db.table:catalog=@missing;schema=@missing;table=u:LOGS","mappingLine",5);
        var path=Map.of("operation",op,"table",table,"repository",page.location("p/R.java",1,"id","R"),
                "entity",page.location("p/E.java",7),"dispatch","unknown","execution","unknown");
        page.candidates.add(Map.of("service",site,"implementation",site,"call",call,"paths",List.of(path),"dispatch","unknown"));
        return page;
    }

    @Test void noProviderSpellingCannotInventCase() {
        var partial=page("doWork");
        var result=partial.finish("candidates",FLAGS);
        assertThat(result).containsEntry("observedPaths",1).containsEntry("omittedPaths",0);
        assertThat(partial.limits).containsExactly("table_spelling_unavailable");
        assertThat(result.toString()).doesNotContain("answer=");
        assertThat(result.toString()).contains("mappingLine=5","table=u:LOGS");
    }

    @Test void byteBoundIncludesMetadataAndUnicode() {
        var fit=page("a".repeat(1200)).finish("candidates",FLAGS);
        assertThat(fit).containsEntry("verification","strict").containsEntry("resolution","indexed");
        assertThat(AgentLookup.size(fit)).isLessThanOrEqualTo(6144);
        var large=page("界".repeat(1200)).finish("candidates",FLAGS);
        assertThat(large).containsEntry("error","response_limit");
        assertThat(large.keySet()).containsExactlyInAnyOrder("status","error","next");
        assertThat(large.toString()).doesNotContain("p/S","p/Web","界");
    }

    @Test void earlierProviderHasNoNewAuthority() {
        ServiceSyntax.Tables legacy=(a,b,c)->Optional.of(new ServiceSyntax.Tables.Location(9,7));
        assertThat(legacy.explicitTable(null,"","")).contains(new ServiceSyntax.Tables.Location(9,7));
        assertThat(legacy.spelling(null,"","",key->true)).isEmpty();
    }

    @Test void longestFittingPrefixCountsUnequalPathSets() {
        var mixed=page("first");
        mixed.candidates.add(page("second").candidates.getFirst());
        var huge=new LinkedHashMap<>(page("z".repeat(4000)).candidates.getFirst());
        var original=((List<?>)huge.get("paths")).getFirst();
        var more=new ArrayList<Object>();
        for(int i=0;i<3;i++) {
            var copy=new LinkedHashMap<Object,Object>((Map<?,?>)original);
            copy.put("operation",mixed.location("p/S.java",11+i,"name","fetch"+i,
                    "kind","source_observation","methodResolution","unresolved"));
            more.add(copy);
        }
        huge.put("paths",more);
        mixed.candidates.add(huge);
        var partial=new LinkedHashMap<>(page("last").candidates.getFirst());
        partial.put("paths",List.of());
        mixed.candidates.add(partial);

        var result=mixed.finish("candidates",FLAGS);
        assertThat(result).containsEntry("observedBranches",4).containsEntry("observedPaths",5)
                .containsEntry("omittedBranches",2).containsEntry("omittedPaths",3);
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(6144);
        assertThat(mixed.limits).containsExactly("bytes","table_spelling_unavailable");
        var shown=(List<?>)result.get("candidates");
        assertThat(shown).hasSize(2);
        for(int i=0;i<2;i++) {
            var branch=(Map<?,?>)shown.get(i);
            assertThat(((Map<?,?>)branch.get("implementation")).get("name")).isEqualTo(i==0?"first":"second");
            var path=(Map<?,?>)((List<?>)branch.get("paths")).getFirst();
            assertThat(path.get("ref")).isEqualTo(Map.of("branch",i,"path",0));
        }
    }
}
