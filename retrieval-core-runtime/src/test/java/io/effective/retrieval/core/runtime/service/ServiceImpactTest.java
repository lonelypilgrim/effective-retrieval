package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import static io.effective.retrieval.core.runtime.service.ServiceImpact.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ServiceImpactTest {
    static final String TARGET="java.method:app.Worker#save()";
    static final String PORT="java.method:app.Port#save()";
    static final String ENDPOINT="spring.endpoint:app.Web#post()";
    static final String WEB="java.method:app.Web#post()";
    static final Map<String,Object> STRICT=Map.of("verification","strict");
    static Lead lead(String route) {
        return new Lead("POST",route,ENDPOINT,WEB,PORT,"site","INFERRED","edge");
    }

    final ServiceImpact impact=new ServiceImpact();
    final ServicePage page=new ServicePage("/ok","POST",false,"g",true);
    final Map<String,Object> branch=new HashMap<>();
    final Map<String,Object> call=new HashMap<>();
    final Map<String,Object> bridge=new HashMap<>();
    {
        page.data.put("handler",Map.of("id",WEB));
        page.data.put("endpoint",ENDPOINT);
        branch.put("service",Map.of("id",PORT));
        branch.put("implementation",Map.of("id",TARGET));
        call.put("caller",WEB);
        call.put("callee",PORT);
        call.put("proof","site");
        call.put("confidence","INFERRED");
        branch.put("call",call);
        bridge.put("source",TARGET);
        bridge.put("target",PORT);
        bridge.put("proof","edge");
        bridge.put("confidence","EXACT");
        branch.put("override",bridge);
    }

    @Test void aDifferentWitnessCannotProveAnOtherwiseIdenticalRoute() {
        Lead l=lead("/ok");
        assertThat(l.matches(TARGET,page,branch)).isTrue();
        for(var data:List.of(bridge,call)) {
            for(String key:data.keySet()) {
                Object value=data.put(key,"unrelated");
                assertThat(l.matches(TARGET,page,branch)).as(key).isFalse();
                data.put(key,value);
                assertThat(l.matches(TARGET,page,branch)).isTrue();
            }
        }
        branch.put("direct",Map.of("line",1));
        assertThat(l.matches(TARGET,page,branch)).isFalse();
        branch.remove("direct");
        assertThat(l.matches(PORT,page,branch)).isFalse();
        for(String key:List.of("service","implementation","call","override")) {
            var value=branch.remove(key);
            assertThat(l.matches(TARGET,page,branch)).isFalse();
            branch.put(key,value);
        }
        for(String key:List.of("handler","endpoint","route","verb")) {
            var value=page.data.remove(key);
            assertThat(l.matches(TARGET,page,branch)).isFalse();
            page.data.put(key,value);
        }
        assertThat(lead("/other").matches(TARGET,page,branch)).isFalse();
        call.put("confidence","EXACT");
        var exact=new Lead("POST","/ok",ENDPOINT,WEB,PORT,"site","EXACT","edge");
        assertThat(exact.matches(TARGET,page,branch)).isTrue();
        assertThat(l.matches(TARGET,page,branch)).isFalse();
    }

    @Test void directEvidenceRequiresSameDeclarationAndMarker() {
        var direct=new Lead("POST","/ok",ENDPOINT,WEB,TARGET,"site","EXACT",null);
        branch.remove("override");
        call.put("confidence","EXACT");
        call.put("callee",TARGET);
        branch.put("service",branch.get("implementation"));
        assertThat(direct.matches(TARGET,page,branch)).isFalse();
        branch.put("direct",Map.of("line",1));
        assertThat(direct.matches(TARGET,page,branch)).isTrue();
        branch.put("override",bridge);
        assertThat(direct.matches(TARGET,page,branch)).isFalse();
        branch.remove("override");
        branch.put("implementation",Map.of("id",PORT));
        assertThat(direct.matches(TARGET,page,branch)).isFalse();
        branch.put("implementation",branch.get("service"));
        call.put("callee",PORT);
        assertThat(direct.matches(TARGET,page,branch)).isFalse();
        branch.put("service",Map.of("id",PORT));
        var fake=new Lead("POST","/ok",ENDPOINT,WEB,PORT,"site","EXACT",null);
        assertThat(fake.matches(TARGET,page,branch)).isFalse();
    }

    @Test void boundedDistinctLeadsAllowDuplicatesUntilFirstOverflow() {
        for(int i=0;i<32;i++) {
            impact.offer(lead("/"+i));
            impact.offer(lead("/"+i));
        }
        assertThat(impact.leads).hasSize(32);
        assertThat(impact.limits).isEmpty();
        impact.offer(lead("/31"));
        assertThat(impact.limits).isEmpty();
        impact.offer(lead("/32"));
        assertThat(impact.limits).containsExactly("lead_limit");
        assertThat(impact.leads).hasSize(32);
        var it=impact.leads.iterator();
        for(int i=0;i<32;i++) assertThat(it.next()).isEqualTo(lead("/"+i));
        assertThat(it.hasNext()).isFalse();
    }

    @Test void refuseCrossingListBudgetEvenWithSparseLinks() {
        for(int i=0;i<256;i++) assertThat(impact.reserve(true)).isTrue();
        assertThat(impact.limits).isEmpty();
        assertThat(impact.reserve(true)).isFalse();
        assertThat(impact.limits).containsExactly("graph_limit");
    }

    @Test void crossingEdgeBudgetRejectsWholeList() {
        for (int i=0;i<4;i++) {
            assertThat(impact.reserve(true)).isTrue();
            for (int j=0;j<1024;j++) assertThat(impact.reserve(false)).isTrue();
        }
        assertThat(impact.reserve(true)).isTrue();
        assertThat(impact.limits).isEmpty();
        assertThat(impact.reserve(false)).isFalse();
        assertThat(impact.limits).containsExactly("graph_limit");
    }

    @Test void malformedOrOversizedMappingsCannotSupplyFallbacks() {
        for(Object bad:List.of(42,"GET",List.of(),Collections.nCopies(65,"GET"))) {
            var fresh=new ServiceImpact();
            assertThat(fresh.values(bad,true)).isEmpty();
            assertThat(fresh.limits).containsExactly("unsupported_mapping");
            assertThat(fresh.unsupported).isOne();
        }
        assertThat(impact.values(List.of("POST","GET","GET","PUT","DELETE","PATCH","ANY","get",false),true))
                .containsExactly("DELETE","GET","PATCH","POST","PUT");
        assertThat(impact.unsupported).isEqualTo(3);
        assertThat(impact.values(List.of("/z","/a","/z","/**","bad","/"+"q".repeat(512)),false))
                .containsExactly("/a","/z");
        assertThat(impact.unsupported).isEqualTo(6);
        assertThat(impact.limits).containsExactly("unsupported_mapping");
        assertThat(impact.values(List.of("/","/{item}"),false)).containsExactly("/","/{item}");
    }

    @Test void neverSqueezeAnUnfitFirstConfirmation() {
        impact.rows.add(Map.of("private","日".repeat(2100)));
        impact.rows.add(Map.of("other","ok"));
        var result=impact.finish(STRICT,"g",Map.of("id",TARGET));
        assertThat(result).containsEntry("error","response_limit");
        assertThat(result).doesNotContainKeys("target","candidates","generation");
        assertThat(result.toString()).doesNotContain("日","other",TARGET);
    }

    @Test void clippingCountsWholeSuffixWithMetadata() {
        var first=Map.<String,Object>of("value","Ł".repeat(2000));
        impact.rows.add(first);
        impact.rows.add(Map.of("value","Ł".repeat(1200)));
        impact.rows.add(Map.of("value","ok"));
        var result=impact.finish(STRICT,"g",Map.of("id",TARGET));
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(6144);
        assertThat(result).containsEntry("candidates",List.of(first));
        assertThat(result).containsEntry("omitted",2);
        assertThat(result).containsEntry("status","candidates");
        assertThat(result).containsEntry("limits",Set.of("bytes"));
        assertThat(result).containsEntry("verification","strict");
        assertThat(result).containsEntry("currentComplete","unknown");
        assertThat(result).containsEntry("indexedComplete",false);
        assertThat(result).containsEntry("coverage","open");
        for(String key:List.of("dispatch","execution","sql","backingStore"))
            assertThat(result).containsEntry(key,"unknown");
    }

    @Test void noConfirmationIsOpen() {
        impact.reject("non_handler");
        var result=impact.finish(Map.of(),"g",Map.of("id",TARGET));
        assertThat(result).containsEntry("status","no_candidates");
        assertThat(result).containsEntry("candidates",List.of());
        assertThat(result).containsEntry("unsupported",1);
        assertThat(result).containsEntry("omitted",0);
        assertThat(result).containsEntry("generation","g");
        assertThat(result).containsEntry("coverage","open");
        assertThat(result).doesNotContainKeys("indexedComplete","verification");
    }
    @Test void declarationOverheadCanRefuseWithoutReturningToken() {
        var target=Map.<String,Object>of("id",TARGET,"line",3,"path","src/Run.java");
        String token="b".repeat(32);
        var withGrant=new HashMap<>(target);
        withGrant.put("sourceRole","declaration");
        withGrant.put("sourceRef",token);
        impact.rows.add(Map.of("body","x"));
        int remaining=6144-AgentLookup.size(impact.finish(STRICT,"g",target));
        impact.rows.set(0,Map.of("body","x".repeat(remaining+1)));
        assertThat(AgentLookup.size(impact.finish(STRICT,"g",target))).isEqualTo(6144);
        var denied=impact.finish(STRICT,"g",withGrant);
        assertThat(denied).containsEntry("error","response_limit");
        assertThat(denied).doesNotContainKeys("target","generation","candidates");
        assertThat(denied.toString()).doesNotContain(token);
    }
}
