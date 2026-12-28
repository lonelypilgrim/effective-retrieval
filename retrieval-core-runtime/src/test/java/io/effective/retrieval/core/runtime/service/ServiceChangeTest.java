package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static io.effective.retrieval.core.runtime.service.VerifiedEvidenceTest.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ServiceChangeTest {
    @TempDir Path root;
    Fixture f;
    String generation;
    Artifact implementation;
    final List<String> declarations=new ArrayList<>();
    final List<String> annotated=new ArrayList<>();
    final List<String> checked=new ArrayList<>();
    AgentCallers agent;

    @BeforeEach void setup() throws Exception {
        f=new Fixture(root);
        generation=f.base.generation;
        f.methods.clear();
        f.links.clear();
        f.facts.clear();
        f.args.put("serviceChange",true);
        implementation=declare("A","java.class",false);
        agent=f.agent(new Probe() {
            @Override public int methodLine(Artifact method,String source) {
                ServiceChangeTest.this.declarations.add(method.id());
                assertThat(source.lines().toList().get(1)).contains("save()");
                return 2;
            }
            @Override public Set<String> annotationNames(Artifact method,String source) {
                annotated.add(method.id());
                assertThat(source).contains("void run()");
                return Set.of();
            }
            @Override public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
                checked.add(edge.id());
                if (edge.id().startsWith("unresolved")) return List.of();
                assertThat(source.lines().toList().get(2)).isEqualTo(" A.save();");
                return List.of(new Token(0,3,4),new Token(1,3,4));
            }
        },f.base.refs);
    }

    Artifact add(String kind,String name,String qualified,String path,Map<String,Object> fields,int line) {
        var proof=new Evidence("java-source",path,line,line,name,"source",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        var item=new Artifact(kind+":"+qualified,kind,"p",name,qualified,"method","",path,fields,
                "java-source",generation,List.of(proof));
        f.methods.add(item);
        return item;
    }

    Artifact declare(String type,String kind,boolean test) throws Exception {
        String path=type+".java";
        Files.writeString(root.resolve(path),"package p; "+kind.substring(5)+" "+type+" {\n void save() {}\n}\n");
        add(kind,type,"p."+type,path,Map.of("testScope",test),1);
        return add("java.method","save","p."+type+"#save()",path,Map.of("testScope",test,"containingType","p."+type),2);
    }

    Artifact caller(String name,Boolean test) throws Exception {
        String path=name+".java";
        Files.writeString(root.resolve(path),"package p; class "+name+" {\n void run() {\n A.save();\n }\n}\n");
        return add("java.method","run","p."+name+"#run()",path,test==null?Map.of():Map.of("testScope",test),2);
    }

    void edge(String id,Artifact from,Artifact to,String relation,Confidence confidence,int count) {
        var evidence=new ArrayList<Evidence>();
        for(int i=0;i<count;i++) {
            evidence.add(new Evidence("java-source",from.sourceLocation(),3,3,"proof"+i,"source",confidence,EvidencePrecision.EXACT_RANGE));
        }
        f.links.add(new Link(id,from.id(),to.id(),relation,confidence,"source",Map.of(),"java-source",generation,evidence));
    }

    Artifact contract(String type) throws Exception {
        var api=declare(type,"java.interface",false);
        edge("bridge-"+type,implementation,api,"overrides",Confidence.EXACT,1);
        return api;
    }

    void calls(String id,Artifact from,Artifact to) {
        edge(id,from,to,"calls",Confidence.INFERRED,2);
    }

    void publish() throws Exception {
        var grouped=f.methods.stream().collect(java.util.stream.Collectors.groupingBy(Artifact::sourceLocation));
        for(var entry:grouped.entrySet()) {
            var path=entry.getKey();
            var ids=entry.getValue().stream().map(Artifact::id).toList();
            f.facts.put(path,new FileFactCache.FileFactEntry(FileFactCache.contentHash(Files.readAllBytes(root.resolve(path))),
                    entry.getValue(),List.of(),List.of("java-source"),ids));
        }
        f.save();
    }

    Map<String,Object> page() {
        var result=agent.callers(f.args);
        assertThat(result).doesNotContainKey("error").containsEntry("generation",generation);
        assertThat(result.toString()).doesNotContain("sourceRef","fileRef","cursor");
        assertThat(f.base.refs.size()).isZero();
        return result;
    }

    void refuses(String code) {
        assertThat(agent.callers(f.args)).containsOnlyKeys("status","error","next").containsEntry("error",code);
        assertThat(f.base.refs.size()).isZero();
    }

    List<Object> values(Map<String,Object> page,String array,String field) {
        return ((List<?>)page.get(array)).stream().map(row->(Object)((Map<?,?>)row).get(field)).toList();
    }

    @Test void optionalIntentAbsentOnWarmInterfaceProof() throws Exception {
        var port=contract("B");
        calls("controller",caller("WebController",false),implementation);
        calls("test",caller("Spec",true),port);
        publish();
        var original=page();
        assertThat(original.toString()).doesNotContain("testRole","testReason");
        f.args.put("testRoles",true);
        var labelled=page();
        assertThat(labelled).doesNotContainKey("testRoles").containsEntry("roleCount",2);
        assertThat(values(labelled,"sites","callee")).containsExactly(A,B);
        assertThat(values(labelled,"sites","kind")).containsExactly("controller","test_source");
        assertThat(values(labelled,"sites","testRole")).containsExactly(null,"unknown");
        assertThat(values(labelled,"sites","testReason")).containsExactly(null,"uncertain");
        assertThat(f.base.refs.evidenceWork().edgeHits).isEqualTo(2);
        assertThat(checked).containsExactly("controller","test");
        f.args.remove("testRoles");
        assertThat(page()).isEqualTo(original);
    }

    @Test void oneAuthenticatedObservationCoversAllTargetsAndRechecksWarmSources() throws Exception {
        var port=contract("B");
        var web=caller("WebController",false);
        calls("direct",web,implementation);
        calls("interface",web,port);
        calls("test",caller("Spec",true),port);
        publish();
        var cold=page();
        assertThat(cold).containsEntry("roleCount",3).containsEntry("unresolvedCount",0);
        assertThat(values(cold,"sites","callee")).containsExactly(A,B,B);
        assertThat(values(cold,"sites","proof")).containsExactly("direct","test","interface");
        assertThat(values(cold,"sites","evidenceIndex")).containsExactly(0,0,0);
        var first=f.base.refs.evidenceWork();
        assertThat(first.decodes).isOne();
        assertThat(first.inventoryHits).isZero();
        assertThat(first.before).isEqualTo(4);
        assertThat(first.after).isEqualTo(4);
        assertThat(first.invocations).isEqualTo(3);
        assertThat(first.declarations).isEqualTo(2);
        assertThat(page()).isEqualTo(cold);
        var warm=f.base.refs.evidenceWork();
        assertThat(warm.decodes).isZero();
        assertThat(warm.inventoryHits).isOne();
        assertThat(warm.methodHits).isEqualTo(2);
        assertThat(warm.edgeHits).isEqualTo(3);
        assertThat(warm.before).isEqualTo(4);
        assertThat(warm.after).isEqualTo(4);
        assertThat(declarations).containsExactly(A,B);
        assertThat(annotated).containsExactly(web.id(),web.id());
        Files.writeString(root.resolve("B.java"),"interface B {}");
        refuses("evidence_unavailable");
    }

    @Test void unknownScopeCountsBeforeFilteringAndUnresolvedSitesNeverEnrich() throws Exception {
        calls("unknown",caller("UnknownController",null),implementation);
        calls("unresolved-web",caller("BadController",false),implementation);
        calls("tests",caller("TestController",true),implementation);
        publish();
        f.args.put("evidenceRole","test");
        var tests=page();
        assertThat(tests).containsEntry("roleCount",1).containsEntry("unresolvedCount",2);
        assertThat(values(tests,"sites","kind")).containsExactly("test_source");
        assertThat(checked).containsExactly("tests");
        f.args.put("evidenceRole","controller");
        assertThat(page()).containsEntry("unresolvedCount",4).containsEntry("status","no_sites");
        assertThat(checked).containsExactly("tests","unresolved-web");
        assertThat(annotated).isEmpty();
    }

    @Test void firstEightCanonicalInterfacesOnlyAndSeparateUnsupportedCounts() throws Exception {
        var skipped=contract("Z");
        calls("outside",caller("OutsideController",false),skipped);
        for(String name:List.of("J","D","C","B","I","H","G","F","E")) contract(name);
        edge("inferred",implementation,declare("Weak","java.interface",false),"overrides",Confidence.INFERRED,1);
        edge("base",implementation,declare("Base","java.class",false),"overrides",Confidence.EXACT,1);
        edge("test",implementation,declare("Test","java.interface",true),"overrides",Confidence.EXACT,1);
        publish();
        Files.delete(root.resolve("Z.java"));
        Files.delete(root.resolve("OutsideController.java"));
        var page=page();
        assertThat(page).containsEntry("omittedContractCount",2).containsEntry("unsupportedOverrideCount",3)
                .containsEntry("roleCount",0).containsEntry("omittedCount",0).containsEntry("truncated",true)
                .containsEntry("status","no_sites");
        assertThat(values(page,"contracts","override")).containsExactly("bridge-B","bridge-C","bridge-D","bridge-E",
                "bridge-F","bridge-G","bridge-H","bridge-I");
        assertThat(declarations).containsExactly(A,B,"java.method:p.C#save()","java.method:p.D#save()",
                "java.method:p.E#save()","java.method:p.F#save()","java.method:p.G#save()","java.method:p.H#save()","java.method:p.I#save()");
        assertThat(checked).isEmpty();
        f.args.put("maxBytes",1024);
        refuses("response_limit");
    }

    @ParameterizedTest @ValueSource(ints={128,129})
    void enrichmentBoundPrecedesDisplayLimit(int count) throws Exception {
        for(int i=count-1;i>=0;i--) {
            String type=String.format(Locale.ROOT,"Job%03dController",i);
            calls(type,caller(type,false),implementation);
        }
        publish();
        f.args.put("maxBytes",32768);
        if(count==129) {
            refuses("evidence_unavailable");
            assertThat(annotated.size()).isLessThanOrEqualTo(128);
            return;
        }
        var page=page();
        assertThat(page).containsEntry("roleCount",128).containsEntry("omittedCount",118);
        assertThat(values(page,"sites","proof")).containsExactly("Job000Controller","Job001Controller","Job002Controller",
                "Job003Controller","Job004Controller","Job005Controller","Job006Controller","Job007Controller",
                "Job008Controller","Job009Controller");
        f.args.put("limit",50);
        var largest=page();
        assertThat(largest).containsEntry("omittedCount",78);
        assertThat(values(largest,"sites","proof")).hasSize(50).endsWith("Job049Controller");
    }

    @ParameterizedTest @ValueSource(ints={10000,10001})
    void rawEvidenceAcrossTargetsIncludesOtherScope(int count) throws Exception {
        var port=contract("B");
        var test=caller("Spec",true);
        edge("first",test,implementation,"calls",Confidence.EXACT,5000);
        edge("second",test,port,"calls",Confidence.EXACT,count-5000);
        f.args.put("evidenceRole","controller");
        publish();
        if(count==10000) assertThat(page()).containsEntry("roleCount",0).containsEntry("unresolvedCount",0);
        else refuses("evidence_unavailable");
        assertThat(checked).isEmpty();
    }

    @Test void oversizedSingleCallsEdgeRefusesBeforeTokenLookup() throws Exception {
        edge("too-many",caller("JobController",false),implementation,"calls",Confidence.EXACT,10001);
        publish();
        refuses("evidence_unavailable");
        assertThat(checked).isEmpty();
    }

    @ParameterizedTest @ValueSource(ints={10000,10001})
    void unsupportedAdjacencyStillConsumesVisitBudget(int count) throws Exception {
        for(int i=0;i<count;i++) edge("other"+i,implementation,implementation,"other"+i,Confidence.EXACT,1);
        publish();
        if(count==10000) assertThat(page()).containsEntry("unsupportedOverrideCount",0);
        else refuses("evidence_unavailable");
    }

    @Test void staleGenerationStopsBeforeDeclarationOrGraphTraversal() throws Exception {
        publish();
        f.args.put("generation","wrong");
        refuses("evidence_unavailable");
        assertThat(declarations).isEmpty();
        assertThat(f.base.refs.evidenceWork().before).isZero();
        assertThat(checked).isEmpty();
    }

    @Test void testImplementationIsNotAProductionSelection() throws Exception {
        var test=declare("Test","java.class",true);
        f.args.put("id",test.id());
        publish();
        refuses("invalid_request");
        assertThat(checked).isEmpty();
    }

    Artifact bind(Artifact caller,String qualified,String path,Confidence confidence,List<String> verbs,List<String> routes) {
        var endpoint=add("spring.endpoint","run",qualified,path,Map.of("httpMethods",verbs,"urlPatterns",routes),2);
        edge(qualified,endpoint,caller,"spring.endpoint.handled_by",confidence,1);
        return endpoint;
    }

    @Test void operationRequiresOneExactLocalBindingAndFullySupportedValues() throws Exception {
        var good=caller("AController",false);
        calls("good",good,implementation);
        var endpoint=bind(good,good.qualifiedName(),good.sourceLocation(),Confidence.EXACT,
                List.of("POST","GET","POST"),List.of("/z","/a","/a"));
        for(String type:List.of("Weak","Foreign","Ambiguous","Empty","Unknown","Pattern","Excess","Shared")) {
            var web=caller(type+"Controller",false);
            calls(type,web,implementation);
            var bound=bind(web,web.qualifiedName(),type.equals("Foreign")?good.sourceLocation():web.sourceLocation(),
                    type.equals("Weak")?Confidence.INFERRED:Confidence.EXACT,
                    switch(type) {
                        case "Empty" -> List.of();
                        case "Unknown" -> List.of("GET","HEAD");
                        case "Excess" -> Collections.nCopies(65,"GET");
                        default -> List.of("GET");
                    },type.equals("Pattern")?List.of("/ok","/bad?"):List.of("/ok"));
            if (type.equals("Ambiguous"))
                bind(web,"another",web.sourceLocation(),Confidence.EXACT,List.of("POST"),List.of("/other"));
            if (type.equals("Shared"))
                edge("second-handler",bound,caller("Another",false),"spring.endpoint.handled_by",Confidence.EXACT,1);
        }
        publish();
        var answer=page();
        assertThat(answer).containsEntry("roleCount",9);
        var rows=(List<?>)answer.get("sites");
        var first=(Map<?,?>)rows.getFirst();
        assertThat(first.get("caller")).isEqualTo(good.id());
        assertThat(first.get("operation")).isEqualTo(Map.of("id",endpoint.id(),"methods",List.of("GET","POST"),
                "patterns",List.of("/a","/z")));
        for(Object row:rows.subList(1,rows.size())) {
            var site=(Map<?,?>)row;
            assertThat(site.get("kind")).isEqualTo("controller");
            assertThat(site.containsKey("operation")).as(site.get("proof").toString()).isFalse();
        }
    }

    @Test void graphReplacementAtSameGenerationCannotReuseWarmEvidence() throws Exception {
        var web=caller("WebController",false);
        calls("initial",web,implementation);
        publish();
        assertThat(values(page(),"sites","proof")).containsExactly("initial");
        f.links.clear();
        calls("replacement",web,implementation);
        publish();
        refuses("evidence_unavailable");
        assertThat(checked).containsExactly("initial");
    }

    @Test void simultaneousInterfacesAreGroupedByFullIdBeforeRoleInterleaving() throws Exception {
        var z=contract("Z");
        var b=contract("B");
        var web=caller("ZController",false);
        calls("third",web,z);
        calls("second",web,b);
        calls("first",caller("AController",false),b);
        calls("test",caller("Spec",true),z);
        publish();
        var all=page();
        assertThat(values(all,"contracts","id")).containsExactly(B,z.id());
        assertThat(values(all,"sites","proof")).containsExactly("first","test","second","third");
        assertThat(values(all,"sites","callee")).containsExactly(B,z.id(),B,z.id());
        f.args.put("limit",2);
        var prefix=page();
        assertThat(values(prefix,"sites","proof")).containsExactly("first","test");
        assertThat(prefix).containsEntry("roleCount",4).containsEntry("omittedCount",2).containsEntry("truncated",true);
    }
}
