package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.TestIdentityProvider;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class JUnitIdentityTest {
    static final String J="tests-junit",JAVA="java-source",GEN="artifacts-1",PATH="src/test/java/p/Pay.java";
    static final String ID="test.junit.method:p.Pay#run",METHOD="java.method:p.Pay#run()";
    static final Confidence EXACT=Confidence.EXACT;
    static final EvidencePrecision RANGE=EvidencePrecision.EXACT_RANGE;
    final TestIdentityProvider provider=new JUnitRetrievalPlugin();
    Evidence proof(String owner,int start,int end) {
        return new Evidence(owner,PATH,start,end,"run","proof",EXACT,RANGE);
    }
    Artifact test(String id,String owner,String gen,String name,Map<String,Object> fields,Evidence... evidence) {
        return new Artifact(id,"test.junit.method","root",name,"p.Pay#run","case","",PATH,fields,owner,gen,List.of(evidence));
    }
    Artifact test() {
        return test(ID,J,GEN,"run",Map.of("testClass","p.Pay"),proof(J,5,12));
    }
    Artifact method(String id,String owner,String path,String gen,Map<String,Object> fields,Evidence e) {
        return new Artifact(id,"java.method","root","run",id.substring(12),"method","",path,fields,owner,gen,List.of(e));
    }
    Artifact method(String id) {
        return method(id,JAVA,PATH,GEN,Map.of("testScope",true),proof(JAVA,4,12));
    }
    Link link(String from,String to,String type,String producer,String gen,Confidence c,Evidence... evidence) {
        return new Link(from+":"+type+":"+to,from,to,type,c,"proof",Map.of(),producer,gen,List.of(evidence));
    }
    Link sibling(String to) {
        return link(ID,to,"same_method_as",J,GEN,EXACT,proof(J,5,12));
    }
    boolean matches(Artifact test,Artifact method,Link link,int line) {
        return provider.matches(test,method,link,line,Set.of("org.junit.Test"));
    }
    @Test void exactSiblingAndRangeIncludingParameters() {
        assertThat(matches(test(),method(METHOD),sibling(METHOD),5)).isTrue();
        String injected="java.method:p.Pay#run(TestInfo)";
        assertThat(matches(test(),method(injected),sibling(injected),5)).isTrue();
        assertThat(matches(test(),method(injected),sibling(METHOD),5)).isFalse();
        assertThat(matches(test(),method(METHOD),sibling(injected),5)).isFalse();
        assertThat(matches(test(),method(METHOD),sibling(METHOD),4)).isFalse();
        assertThat(matches(test(),method(METHOD),sibling(METHOD),6)).isFalse();
        assertThat(matches(test(),method(METHOD),sibling(METHOD),0)).isFalse();
        String other="java.method:other.Pay#run()";
        assertThat(matches(test(),method(other),sibling(other),5)).isFalse();
        String wrong="java.method:p.Pay#runaway()";
        assertThat(matches(test(),method(wrong),sibling(wrong),5)).isFalse();
    }
    @Test void exactDirectedLinksOnly() {
        var target=method(METHOD);
        var test=test();
        var a=proof(J,5,12);
        String type="same_method_as";
        assertThat(matches(test,target,link(METHOD,ID,type,J,GEN,EXACT,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,"calls",J,GEN,EXACT,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,"tests",J,GEN,EXACT,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,JAVA,GEN,EXACT,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,"old",EXACT,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,Confidence.INFERRED,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,Confidence.HEURISTIC,a),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,EXACT,proof(J,4,12)),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,EXACT,proof(J,5,13)),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,EXACT,proof(JAVA,5,12)),5)).isFalse();
        assertThat(matches(test,target,link(ID,METHOD,type,J,GEN,EXACT,a,a),5)).isFalse();
    }
    @Test void testIdentityIsNotInferredFromName() {
        var java=method(METHOD);
        var sibling=sibling(METHOD);
        var evidence=proof(J,5,12);
        Map<String,Object> fields=Map.of("testClass","p.Pay");
        assertThat(matches(test(ID,JAVA,GEN,"run",fields,evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID,J,"old","run",fields,evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID,J,GEN,"other",fields,evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID,J,GEN,"run",Map.of(),evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID,J,GEN,"run",Map.of("testClass","other"),evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID+"2",J,GEN,"run",fields,evidence),java,sibling,5)).isFalse();
        assertThat(matches(test(ID,J,GEN,"run",fields,evidence,evidence),java,sibling,5)).isFalse();
        for(var e:List.of(
                proof(JAVA,5,12),proof(J,5,11),proof(J,5,13),
                new Evidence(J,PATH,5,12,"run","proof",Confidence.INFERRED,RANGE),
                new Evidence(J,PATH,5,12,"run","proof",EXACT,EvidencePrecision.FILE_LEVEL),
                new Evidence(J,"q/Pay.java",5,12,"run","proof",EXACT,RANGE),
                new Evidence(J,PATH,null,null,"run","proof",EXACT,EvidencePrecision.FILE_LEVEL))) {
            var alt=test(ID,J,GEN,"run",fields,e);
            var link=link(ID,METHOD,"same_method_as",J,GEN,EXACT,e);
            assertThat(matches(alt,java,link,5)).as(e.toString()).isFalse();
        }
    }
    @Test void javaEndpointRequiresTestClassificationAndAgreedSpan() {
        var e=proof(JAVA,4,12);
        var t=test();
        var link=sibling(METHOD);
        Map<String,Object> f=Map.of("testScope",true);
        assertThat(matches(t,method(METHOD,J,PATH,GEN,f,e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,"other",GEN,f,e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,"old",f,e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,Map.of(),e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,Map.of("testScope",false),e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,Map.of("testScope","true"),e),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,f,proof(JAVA,6,12)),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,f,proof(JAVA,4,13)),link,5)).isFalse();
        assertThat(matches(t,method(METHOD,JAVA,PATH,GEN,f,proof(JAVA,5,12)),link,5)).isTrue();
    }
    @Test void annotationMustBelongToTheSelectedTestFramework() {
        var test=test();
        var method=method(METHOD);
        var edge=sibling(METHOD);
        for(var supported:List.of("org.junit.Test","org.junit.jupiter.api.Test")) {
            assertThat(provider.matches(test,method,edge,5,Set.of(supported))).isTrue();
            assertThat(provider.matches(test,method,edge,5,Set.of("Other",supported))).isTrue();
            assertThat(provider.matches(test,method,edge,4,Set.of(supported))).isFalse();
        }
        for(var unsupported:List.of("custom.Test","Test","org.junit.jupiter.api.TestFactory","org.junit.Before")) {
            assertThat(provider.matches(test,method,edge,5,Set.of(unsupported))).isFalse();
        }
        assertThat(provider.matches(test,method,edge,5,Set.of())).isFalse();
    }
}
