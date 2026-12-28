package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;
import io.effective.retrieval.core.runtime.service.AgentCallers.Site;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class RankedEvidenceTest {
    final ServiceChangeTest t=new ServiceChangeTest();
    Map<String,Object> args;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.root=root;
        t.setup();
        args=t.f.args;
        args.put("ranked",true);
        args.put("limit",1);
    }

    Map<String,Object> read() {
        var result=t.agent.callers(args);
        assertThat(result).containsEntry("ranked",true).containsEntry("generation",t.generation)
                .containsEntry("indexedComplete",false).containsEntry("currentComplete","unknown");
        assertThat(result.toString()).doesNotContain("Ref","snippet","sourceRole");
        assertThat(t.f.base.refs.size()).isZero();
        return result;
    }

    @Test void roundsAcrossPathsBeforeReturningToEarlierCallee() throws Exception {
        var b=t.contract("B");
        var c=t.contract("C");
        var a=t.caller("AController",false);
        var z=t.caller("ZController",false);
        t.calls("a3",a,c);
        t.calls("a2",a,b);
        t.calls("z2",z,c);
        t.calls("z1",z,b);
        t.calls("a1",a,t.implementation);
        t.calls("test",t.caller("Spec",true),b);
        t.publish();
        args.put("limit",50);
        var all=read();
        assertThat(t.values(all,"sites","proof")).containsExactly("a1","test","z1","a2","z2","a3");
        assertThat(t.values(all,"sites","evidenceIndex")).containsOnly(0);
        assertThat(all).containsEntry("offset",0).containsEntry("roleCount",6).doesNotContainKey("cursor");
        args.put("evidenceRole","controller");
        assertThat(t.values(read(),"sites","proof")).containsExactly("a1","z1","a2","z2","a3");
        args.put("evidenceRole","test");
        assertThat(t.values(read(),"sites","proof")).containsExactly("test");
    }

    @Test void finalPageRetainsContractAndResolutionGapsWithoutContinuingThem() throws Exception {
        var outside=t.contract("Z");
        t.calls("outside",t.caller("OutsideController",false),outside);
        for(String name:List.of("B","C","D","E","F","G","H","I")) t.contract(name);
        t.calls("unresolved",t.caller("Unresolved",true),t.implementation);
        t.calls("first",t.caller("FirstController",false),t.implementation);
        t.calls("last",t.caller("Last",true),t.implementation);
        t.publish();
        Files.delete(t.root.resolve("OutsideController.java"));
        var first=read();
        assertThat(first).containsEntry("roleCount",2).containsEntry("omittedCount",1)
                .containsEntry("omittedContractCount",1).containsEntry("unresolvedCount",2);
        args.put("cursor",first.get("cursor"));
        var last=read();
        assertThat(last).containsEntry("contracts",first.get("contracts")).containsEntry("truncated",true)
                .containsEntry("offset",1).containsEntry("omittedCount",0).containsEntry("omittedContractCount",1)
                .containsEntry("unresolvedCount",2).doesNotContainKey("cursor");
        assertThat(t.values(last,"sites","proof")).containsExactly("last");
        assertThat(read()).isEqualTo(last);
    }

    @Test void noEligibleRowsStillChargesWholeEnvelope() throws Exception {
        for(String type:List.of("B","C","D","E","F","G","H")) t.contract(type);
        t.publish();
        var empty=read();
        assertThat(empty).containsEntry("status","no_sites").containsEntry("sites",List.of())
                .containsEntry("offset",0).containsEntry("roleCount",0).containsEntry("omittedCount",0)
                .containsEntry("truncated",false).doesNotContainKey("cursor");
        int size=AgentLookup.size(empty);
        assertThat(size).isGreaterThan(1024);
        args.put("maxBytes",size);
        assertThat(read()).isEqualTo(empty);
        args.put("maxBytes",size-1);
        t.refuses("response_limit");
    }

    @Test void continuationRechecksPreviouslyDeliveredCallerAndContract() throws Exception {
        var port=t.contract("B");
        t.calls("web",t.caller("WebController",false),port);
        t.calls("spec",t.caller("Spec",true),t.implementation);
        t.publish();
        args.put("cursor",read().get("cursor"));
        assertThat(t.values(read(),"sites","proof")).containsExactly("spec");
        assertThat(t.f.base.refs.evidenceWork().before).isEqualTo(4);
        assertThat(t.f.base.refs.evidenceWork().after).isEqualTo(4);
        Files.writeString(t.root.resolve("WebController.java"),"class Changed {}");
        t.refuses("evidence_unavailable");
    }

    @Test void cursorSeparatesGenerationEvenForIdenticalSettingsAndPin() {
        var page=new CallerPage(args,new ReferenceTree("one","pin",Map.of()),null,8192);
        var different=new CallerPage(args,new ReferenceTree("two","pin",Map.of()),null,8192);
        assertThat(page.cursor(1)).isNotEqualTo(different.cursor(1));
        var other=new CallerPage(args,new ReferenceTree("one","other",Map.of()),null,8192);
        assertThat(page.cursor(1)).isNotEqualTo(other.cursor(1));
        args.put("cursor",page.cursor(1));
        assertThat(page.cursor(1)).isEqualTo(args.get("cursor"));
    }

    @Test void cursorCannotOverrideNewPublicationOrGeneration() throws Exception {
        var web=t.caller("WebController",false);
        t.calls("web",web,t.implementation);
        t.calls("spec",t.caller("Spec",true),t.implementation);
        t.publish();
        args.put("cursor",read().get("cursor"));
        args.put("generation","other");
        t.refuses("evidence_unavailable");
        args.put("generation",t.generation);
        assertThat(read()).containsEntry("offset",1);
        t.f.links.clear();
        t.calls("replacement",web,t.implementation);
        t.publish();
        t.refuses("evidence_unavailable");
    }

    @Test void limitsApplyBeforeRankingAndScope() throws Exception {
        var test=t.caller("Spec",true);
        t.edge("tooMany",test,t.implementation,"calls",Confidence.EXACT,10001);
        args.put("evidenceRole","controller");
        t.publish();
        t.refuses("evidence_unavailable");
        assertThat(t.checked).isEmpty();
    }

    Site site(Artifact caller,Artifact callee,String proof,int line,int column,int index) {
        t.edge(proof,caller,callee,"calls",Confidence.EXACT,11);
        return new Site(caller,t.f.links.getLast(),new Token(index,line,column),false);
    }

    @Test void withinFileTieBreaksAreNumericAndProofStable() throws Exception {
        var a=t.caller("WebController",false);
        var b=t.add("java.method","submit","p.WebController#submit()",a.sourceLocation(),a.fields(),2);
        var second=t.contract("B");
        var first=t.implementation;
        var expected=List.of(site(a,first,"a",2,2,2),site(a,first,"a",2,2,10),
                site(a,first,"z",2,2,0),site(a,first,"a",2,10,0),site(a,first,"a",10,1,0),
                site(b,first,"a",1,1,0),site(a,second,"a",1,1,0));
        var controllers=new ArrayDeque<>(expected.reversed());
        var role=Map.<String,Object>of("kind","controller");
        RankedEvidence.seek(controllers,new ArrayDeque<>(),Map.of(a.id(),role,b.id(),role),0);
        assertThat(controllers).containsExactlyElementsOf(expected);
    }

    @Test void omittedLimitAndExplicitDefaultHaveSeparateContinuations() throws Exception {
        for(int i=0;i<11;i++) t.calls("proof"+i,t.caller("Job"+i+"Controller",false),t.implementation);
        t.publish();
        args.remove("limit");
        var first=read();
        assertThat(first).containsEntry("omittedCount",1);
        args.put("cursor",first.get("cursor"));
        args.put("limit",10);
        t.refuses("invalid_cursor");
        args.remove("limit");
        assertThat(read()).containsEntry("offset",10).doesNotContainKey("cursor");
    }
}
