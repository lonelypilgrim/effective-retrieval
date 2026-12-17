package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;
import org.junit.jupiter.api.Test;
import java.util.*;

class AgentCallersTest {
    static final String FILE="src/main/java/pay/Payments.java";
    static final String ID="java.method:pay.Payments#save()";
    static final String FROM="java.method:pay.Payments#accept()";
    static final String SRC="class Payments {\n void save() {}\n void accept() {\n  save();\n }\n}\n";
    static final ReferenceTree TREE=new ReferenceTree("generation","pin",Map.of(FILE,SRC));
    final AgentReferences refs=new AgentReferences(null,null,true,true,()->1L);
    Artifact method(String id,String path,int line) {
        var e=new Evidence("java-source",path,line,line,"name","source",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        String name=id.substring(id.indexOf('#')+1,id.indexOf('('));
        return new Artifact(id,"java.method","pay",name,id.substring(12),"method","",path,Map.of("testScope",false),
                "java-source","artifacts-1",List.of(e));
    }
    AgentCallers.Target target(String id,String path) {
        return new AgentCallers.Target(method(id,path,2),2,id.substring(id.indexOf('#')+1));
    }
    AgentCallers.Target target() {
        return target(ID,FILE);
    }
    AgentCallers.Site site(String proof,int index,int line,int col) {
        var caller=method(FROM,FILE,3);
        var link=new Link(proof,FROM,ID,"calls",Confidence.INFERRED,"source",Map.of(),"java-source","g",
                Collections.nCopies(index+1,caller.evidence().getFirst()));
        return new AgentCallers.Site(caller,link,new Token(index,line,col),false);
    }
    AgentCallers.Results results(AgentCallers.Site... sites) {
        var result=new AgentCallers.Results();
        for(var site:sites) result.add(site);
        return result;
    }
    Map<String,Object> render(List<AgentCallers.Target> methods,AgentCallers.Results result,
                              Map<String,Object> args,int bytes,ReferenceTree tree) {
        var page=new CallerPage(args,tree,refs.new Pending(),bytes).render(methods,result,"all");
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(bytes);
        assertThat(refs.size()).isZero();
        return page;
    }
    @Test void physicalOrderAndStableEvidenceAcrossInputOrder() {
        var a=site("z",0,4,6);
        var b=site("a",2,4,6);
        var c=site("a",1,4,6);
        var d=site("a",0,4,7);
        var e=site("b",1,3,6);
        for(var ordering:List.of(List.of(a,b,c,d,e),List.of(e,d,c,b,a),List.of(c,a,d,e,b))) {
            var result=new AgentCallers.Results();
            ordering.forEach(result::add);
            assertThat(result.sites).hasSize(3);
            assertThat(result.sites.values()).containsExactly(e,c,d);
            assertThat(result.unresolved).isZero();
            var page=render(List.of(target()),result,Map.of(),4096,TREE);
            assertThat(page).containsEntry("verifiedCount",3);
            assertThat(page).containsEntry("status","verified");
            assertThat(page).containsEntry("truncated",false);
            assertThat(page).doesNotContainKey("cursor");
            var rows=io.effective.retrieval.core.runtime.output.ResponseJson.mapper().valueToTree(page).get("sites");
            assertThat(rows.size()).isEqualTo(3);
            assertThat(rows.get(1).get("evidenceIndex").asInt()).isEqualTo(1);
            assertThat(rows.get(1).get("proof").asText()).isEqualTo("a");
            assertThat(rows.get(1).get("column").asInt()).isEqualTo(6);
            assertThat(rows.get(2).get("column").asInt()).isEqualTo(7);
            assertThat(rows.get(2).get("sourceRef").asText()).isNotEqualTo(rows.get(1).get("sourceRef").asText());
        }
    }
    @Test void emptyResultsHaveOpenWorldSemantics() {
        var none=render(List.of(),results(),Map.of(),1200,TREE);
        assertThat(none).containsEntry("status","no_target");
        assertThat(none).containsEntry("coverage","open");
        assertThat(none).containsEntry("choices",List.of());
        assertThat(none).doesNotContainKeys("sites","target","verifiedCount","cursor");
        var unresolved=results();
        unresolved.unresolved=8;
        var withheld=render(List.of(target()),unresolved,Map.of(),1200,TREE);
        assertThat(withheld).containsEntry("status","no_sites");
        assertThat(withheld).containsEntry("unresolvedCount",8);
        assertThat(withheld).containsEntry("verifiedCount",0);
        assertThat(withheld).containsEntry("sites",List.of());
        assertThat(withheld).containsEntry("execution","unknown");
        assertThat(withheld).containsEntry("dispatch","unknown");
        assertThat(withheld).doesNotContainKeys("choices","cursor");
        assertThat(withheld).containsKey("target");
    }
    @Test void utf8OverflowOnMetadataChoiceOrSiteDoesNotIssueAGrant() {
        var large=target(ID,"あ".repeat(340)+".java");
        var overflow=render(List.of(large),results(),Map.of(),1024,TREE);
        assertThat(overflow).containsEntry("error","increase_max_bytes");
        assertThat(overflow).doesNotContainKeys("sourceRef","sites","target","cursor");
        var ambiguity=render(List.of(large,target()),results(),Map.of(),1024,TREE);
        assertThat(ambiguity).isEqualTo(overflow);
        var more=render(List.of(large,target()),results(),Map.of(),4096,TREE);
        assertThat(more).containsEntry("status","ambiguous");
        assertThat(more.toString()).doesNotContain("sourceRef");
        assertThat(more).doesNotContainKey("sites");
        var rows=results(site("proof",0,4,3));
        var changed=new ReferenceTree("generation","pin",Map.of(FILE,SRC.replace("save();","save(); //"+"甲".repeat(360))));
        var site=render(List.of(target()),rows,Map.of(),1024,changed);
        assertThat(site).isEqualTo(overflow);
        var full=render(List.of(target()),rows,Map.of(),4096,changed);
        assertThat(full).containsEntry("status","verified");
        assertThat(full.toString()).contains("甲".repeat(360));
        int size=AgentLookup.size(full);
        assertThat(size).isGreaterThan(1200);
        var exact=render(List.of(target()),rows,Map.of(),size,changed);
        assertThat(AgentLookup.size(exact)).isEqualTo(size);
        assertThat(render(List.of(target()),rows,Map.of(),size-1,changed)).isEqualTo(overflow);
    }
    @Test void oversizedNextItemIsNeverSkipped() {
        var a=site("x",0,4,3);
        var b=site("x".repeat(2048),0,4,13);
        var r=results(b,a);
        var first=render(List.of(target()),r,Map.of(),1200,TREE);
        assertThat(first).containsEntry("verifiedCount",2);
        assertThat(first).containsEntry("truncated",true);
        assertThat(first).containsKey("cursor");
        assertThat(first.toString()).doesNotContain("xx".repeat(200));
        var next=render(List.of(target()),r,Map.of("cursor",first.get("cursor")),1200,TREE);
        assertThat(next).containsEntry("error","increase_max_bytes");
        assertThat(next).doesNotContainKeys("target","sites","cursor");
        var all=render(List.of(target()),r,Map.of(),8192,TREE);
        assertThat(all).containsEntry("truncated",false);
        assertThat(all.toString()).contains("x".repeat(2048));
    }
    @Test void continuationIsScopedToTheObservation() {
        var methods=List.of(target(),target("java.method:pay.Other#save()",FILE));
        var first=render(methods,results(),Map.of("limit",1),1200,TREE);
        assertThat(first).containsEntry("status","ambiguous");
        assertThat(first).containsEntry("truncated",true);
        var token=first.get("cursor").toString();
        var follow=Map.<String,Object>of("limit",1,"cursor",token);
        var second=render(methods,results(),follow,1200,TREE);
        assertThat(second.toString()).contains("pay.Other").doesNotContain("pay.Payments#save");
        assertThat(second).containsEntry("truncated",false);
        var other=new ReferenceTree("generation","new-pin",TREE.sources());
        var stale=render(methods,results(),follow,1200,other);
        assertThat(stale).containsEntry("error","invalid_cursor");
        assertThat(stale).doesNotContainKeys("choices","target","cursor","sites");
        for(String candidate:List.of("0."+token,"-1."+token,token+"x",token.substring(2),"1."+"f".repeat(32),
                "2147483648."+token.substring(2),"1xyz","2"+token.substring(1))) {
            var invalid=render(methods,results(),Map.of("limit",1,"cursor",candidate),1200,TREE);
            assertThat(invalid).as(candidate).isEqualTo(stale);
        }
    }
    @Test void exactRequestBoundsAndMalformedValues() {
        var request=new HashMap<String,Object>();
        request.put("name","あ".repeat(1024));
        request.put("owner","pay.Payments");
        request.put("signature","save()");
        request.put("id",ID);
        request.put("path",FILE);
        request.put("line",Integer.MAX_VALUE);
        request.put("limit",50);
        request.put("maxBytes",32768);
        request.put("scope","production");
        assertThat(AgentCallers.valid(request)).isTrue();
        for(String key:List.copyOf(request.keySet())) {
            Object old=request.put(key,null);
            assertThat(AgentCallers.valid(request)).as(key).isFalse();
            request.put(key,List.of(old));
            assertThat(AgentCallers.valid(request)).as(key).isFalse();
            request.put(key,old);
            assertThat(AgentCallers.valid(request)).isTrue();
        }
        request.put("path","/home/a.java");
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("path","dir//X.java");
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("path","./File.java");
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("path","C:/File.java");
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("path",FILE);
        request.put("owner",String.valueOf((char)0xd800));
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("owner","example");
        request.put("name","a".repeat(1025));
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("name","𝒜".repeat(1024));
        assertThat(AgentCallers.valid(request)).isTrue();
        request.put("limit",1.2);
        assertThat(AgentCallers.valid(request)).isFalse();
        request.put("limit",1);
        request.put("maxBytes",1024);
        assertThat(AgentCallers.valid(request)).isTrue();
    }
    @Test void providerCannotBeInventedByTheRuntime() {
        var empty=RetrievalRuntimeFactory.withPlugins(List.of());
        assertThrows(NoSuchElementException.class,empty::invocationProvider);
    }
}
