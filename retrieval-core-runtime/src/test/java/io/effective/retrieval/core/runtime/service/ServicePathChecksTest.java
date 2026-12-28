package io.effective.retrieval.core.runtime.service;

import java.util.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.trace.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServicePathChecksTest {
    static final String KIND="spring.endpoint",LINK=KIND+".handled_by";
    static final String ENDPOINT=KIND+":p.Web#go()";
    static final String ID="java.method:p.Web#go()";
    static final String FILE="api/src/main/java/p/Web.java";
    static final Confidence EXACT=Confidence.EXACT;
    static final Confidence HINT=Confidence.HEURISTIC;
    static final String OWNER="testing";
    static final String TYPE="java.interface:p.Port";
    final ServicePage page=new ServicePage("/flow","GET",true,"generation-id");
    final TraceHop handler=new TraceHop(ID,"java.method",LINK,OWNER,FILE,5,8,"reason",EXACT);
    final EntrypointCandidate match=candidate(KIND,"/flow","GET",handler);
    EntrypointCandidate candidate(String kind,String route,String verb,TraceHop hop) {
        return new EntrypointCandidate(ENDPOINT,kind,route,1,"route",
                verb==null?List.of():List.of(verb),hop,"");
    }
    EntrypointTraceResult result(boolean truncated,PageInfo info,GenerationFreshnessState state,EntrypointCandidate... rows) {
        var envelope=new TraceResponseEnvelope("/flow",1,10,null,truncated,null,state,List.of(),info);
        return new EntrypointTraceResult(envelope,List.of(rows),List.of(),List.of(),List.of());
    }
    EntrypointTraceResult current(EntrypointCandidate... rows) {
        var info=new PageInfo(rows.length,rows.length,false,0,null,0,0);
        return result(false,info,GenerationFreshnessState.CURRENT,rows);
    }
    @Test void acceptsExactCompleteAnchors() {
        assertThat(page.anchor(current(match))).isEqualTo(match);
        assertThat(page.anchor(current(candidate(KIND,"/flow","POST",handler)))).isNull();
        assertThat(page.anchor(current(candidate(KIND,"/flow",null,handler)))).isNull();
        assertThat(page.anchor(current(candidate(KIND,"/flow/","GET",handler)))).isNull();
        assertThat(page.anchor(current(candidate(KIND,"/flow/x","GET",handler)))).isNull();
        assertThat(page.anchor(current(candidate(KIND,"/FLOW","GET",handler)))).isNull();
        assertThat(page.anchor(current(candidate("xml.route","/flow","GET",handler)))).isNull();
        assertThat(page.anchor(current(candidate(KIND,"/flow","GET",null)))).isNull();
        assertThat(page.anchor(current())).isNull();
        assertThat(page.limits).isEmpty();
        assertThat(page.anchor(current(match,match))).isNull();
        assertThat(page.limits).containsExactly("multiple_anchors");
        assertThat(page.data.get("candidates")).isEqualTo(List.of());
    }
    @Test void rejectAdvisoryHandlersAndIncorrectLinks() {
        var advisory=new TraceHop(ID,"java.method",LINK,OWNER,FILE,5,8,"partial",HINT);
        var probable=new TraceHop(ID,"java.method",LINK,OWNER,FILE,5,8,"candidate",Confidence.INFERRED);
        var wrong=new TraceHop(ID,"java.method","calls",OWNER,FILE,5,8,"call",EXACT);
        var absent=new TraceHop(ID,"java.method",null,OWNER,FILE,5,8,"unknown",EXACT);
        for(var hop:List.of(advisory,probable,wrong,absent)) {
            assertThat(page.anchor(current(candidate(KIND,"/flow","GET",hop)))).isNull();
            assertThat(page.data.containsKey("endpoint")).isFalse();
            assertThat(page.data.containsKey("handler")).isFalse();
        }
    }
    @Test void refusePartialWindowsEvenWhenFirstCandidateIsExact() {
        var complete=new PageInfo(1,1,false,0,null,0,0);
        var partial=new PageInfo(2,1,true,1,"next",5,2);
        for(var frame:List.of(result(true,complete,GenerationFreshnessState.CURRENT,match),
                result(false,partial,GenerationFreshnessState.CURRENT,match),
                result(false,null,GenerationFreshnessState.CURRENT,match),
                result(true,partial,GenerationFreshnessState.CURRENT,match,match))) {
            var reply=new ServicePage("/flow","GET",false,"g");
            assertThat(reply.anchor(frame)).isNull();
            assertThat(reply.limits).containsExactly("anchor_window");
            assertThat(reply.candidates).isEmpty();
            assertThat(reply.data.containsKey("endpoint")).isFalse();
        }
        for(var state:GenerationFreshnessState.values()) {
            if (state==GenerationFreshnessState.CURRENT) continue;
            assertThrows(IllegalArgumentException.class,()->page.anchor(result(false,complete,state,match)));
        }
    }
    @Test void typedLocationsAreRelativeAndModuleHintsAreConservative() {
        var loc=page.location(FILE,12,"id",ID,"start",10,"end",13);
        assertThat(loc).containsEntry("id",ID);
        assertThat(loc).containsEntry("start",10);
        assertThat(loc).containsEntry("end",13);
        assertThat(loc).containsEntry("line",12);
        assertThat(loc).containsEntry("modulePath","api");
        assertThat(loc).containsEntry("path",FILE);
        assertThat(page.location("src/main/java/p/Web.java",1)).containsEntry("modulePath",".");
        assertThat(page.location("libs/"+FILE,1)).containsEntry("modulePath","libs/api");
        assertThat(page.location("src/main/java/"+FILE,1)).doesNotContainKey("modulePath");
        assertThat(page.location("x/main/Web.java",1)).doesNotContainKey("modulePath");
        assertThat(page.location("api/src/test/java/Web.java",1)).doesNotContainKey("modulePath");
        assertThat(page.location("main.java",1)).doesNotContainKey("modulePath");
        for(String path:List.of("/"+FILE,"../"+FILE,"a/../"+FILE,"./"+FILE," ",FILE+"/",FILE+"//a",
                "a\\b",FILE+"\n","C:/Root.java","C:\\Root.java","a/ /b")) {
            assertThrows(IllegalArgumentException.class,()->page.location(path,1));
        }
        assertThrows(IllegalArgumentException.class,()->page.location(FILE,0));
        assertThrows(IllegalArgumentException.class,()->page.location(FILE,-1));
        var base=new ServicePage("/flow","GET",false,"g");
        assertThat(base.location(FILE,1)).doesNotContainKey("modulePath");
        assertThat(base.data).doesNotContainKey("evidencePaths");
        assertThat(page.data).containsEntry("evidencePaths",true);
    }
    @Test void fixedMetadataWithoutAlternatives() {
        var reply=page.finish("no_anchor");
        assertThat(reply).containsEntry("status","no_anchor");
        assertThat(reply).containsEntry("route","/flow");
        assertThat(reply).containsEntry("verb","GET");
        assertThat(reply).containsEntry("execution","unknown");
        assertThat(reply).containsEntry("dispatch","unknown");
        assertThat(reply).containsEntry("generation","generation-id");
        assertThat(reply).containsEntry("coverage","open");
        assertThat(reply).containsEntry("untrusted",true);
        assertThat(reply).containsEntry("candidates",List.of());
        assertThat(reply).containsEntry("limits",Set.of());
        assertThat(reply.get("next").toString()).contains("trace_boundary_flow");
        assertThat(reply).doesNotContainKeys("handler","endpoint","paths","stops","error");
        assertThat(AgentLookup.size(reply)).isLessThan(1024);
    }
    @Test void trimOnlyWholeBranchesEvenWhenStopsDominate() {
        Map<String,Object> keep=Map.of("paths",List.of("first","second"),"stops",List.of("open"));
        Map<String,Object> drop=Map.of("paths",List.of("tail"),"stops",List.of("🚀".repeat(8200)));
        page.candidates.add(keep);
        page.candidates.add(drop);
        page.candidates.add(Map.of("short","later"));
        page.limits.add("paths");
        var reply=page.finish("candidates");
        assertThat(reply).containsEntry("status","candidates");
        assertThat(reply.get("candidates")).isEqualTo(List.of(keep));
        assertThat(reply.get("limits")).isEqualTo(Set.of("paths","bytes"));
        assertThat(reply.toString()).doesNotContain("tail","later","🚀");
        assertThat(reply.toString()).contains("open","first","second");
        assertThat(AgentLookup.size(reply)).isLessThanOrEqualTo(32768);
        assertThat(page.finish("candidates")).isEqualTo(reply);
    }
    @Test void metadataAndFirstItemMustFit() {
        page.candidates.add(Map.of("stops",List.of("あ".repeat(11000))));
        var fail=page.finish("candidates");
        assertThat(fail).containsEntry("status","error");
        assertThat(fail).containsEntry("error","response_limit");
        assertThat(fail).doesNotContainKeys("paths","candidates","limits","generation","handler","stops");
        assertThat(fail.get("next").toString()).isNotBlank();
        assertThat(AgentLookup.size(fail)).isLessThan(512);
        page.candidates.add(Map.of("empty",true));
        assertThat(page.finish("candidates")).isEqualTo(fail);
        page.candidates.clear();
        page.data.put("handler",Map.of("id","x".repeat(32768)));
        assertThat(page.finish("no_candidates")).isEqualTo(fail);
    }
    @Test void inclusiveByteCap() {
        var payload=new HashMap<String,Object>();
        page.candidates.add(payload);
        payload.put("body","");
        int remaining=32768-AgentLookup.size(page.finish("candidates"));
        payload.put("body","x".repeat(remaining));
        var exact=page.finish("candidates");
        assertThat(exact.get("status")).isEqualTo("candidates");
        assertThat(AgentLookup.size(exact)).isEqualTo(32768);
        payload.put("body","x".repeat(remaining+1));
        assertThat(page.finish("candidates")).containsEntry("error","response_limit");
    }
    record Fixture(String id,String kind) implements RetrievalPlugin, ServiceSyntax.Wiring {
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(id,"0.1.0",List.of(),List.of(),List.of(kind),List.of(LINK),
                    List.of(),List.of(),List.of(),List.of());
        }
        public Optional<String> marker(String name) {return Optional.of("fixture");}
    }
    @Test void providerIsUniqueAndDeclared() {
        var empty=RetrievalRuntimeFactory.withPlugins(List.of());
        var wiring=ServiceSyntax.Wiring.class;
        assertThrows(NoSuchElementException.class,()->empty.serviceProvider(wiring,KIND));
        assertThat(empty.ownsServiceEdge(OWNER,KIND,LINK)).isFalse();
        var provider=new Fixture(OWNER,KIND);
        var valid=RetrievalRuntimeFactory.withPlugins(List.of(provider));
        assertThat(valid.serviceProvider(wiring,KIND)).isSameAs(provider);
        assertThat(valid.serviceProvider(wiring,KIND).marker("any")).contains("fixture");
        assertThat(valid.ownsServiceEdge(OWNER,KIND,LINK)).isTrue();
        assertThat(valid.ownsServiceEdge("other",KIND,LINK)).isFalse();
        assertThat(valid.ownsServiceEdge(OWNER,"other.kind",LINK)).isFalse();
        assertThat(valid.ownsServiceEdge(OWNER,KIND,"declares")).isFalse();
        assertThrows(NoSuchElementException.class,()->valid.serviceProvider(wiring,"other.kind"));
        assertThrows(NoSuchElementException.class,()->valid.serviceProvider(ServiceSyntax.class,KIND));
        assertThrows(NoSuchElementException.class,()->valid.serviceProvider(ServiceSyntax.Tables.class,KIND));
        var unrelated=RetrievalRuntimeFactory.withPlugins(List.of(new Fixture("other","other.kind"),provider));
        assertThat(unrelated.serviceProvider(wiring,KIND)).isSameAs(provider);
        var conflict=RetrievalRuntimeFactory.withPlugins(List.of(new Fixture("other",KIND),provider));
        assertThrows(IllegalArgumentException.class,()->conflict.serviceProvider(wiring,KIND));
        var reversed=RetrievalRuntimeFactory.withPlugins(List.of(provider,new Fixture("other",KIND)));
        assertThrows(IllegalArgumentException.class,()->reversed.serviceProvider(wiring,KIND));
    }
    @Test void indexMappingsAreLiteralOnlyAndNeverCoerced() {
        var endpoint=new Artifact(ENDPOINT,KIND,"m","go","p.Web#go()","endpoint","",FILE,
                Map.of("httpMethods",List.of("POST",false),"urlPatterns",List.of("/items/{id}",5)),
                OWNER,"artifacts-1",List.of(evidence));
        var routes=EntrypointTraceReadModel.storedPatterns(endpoint);
        var verbs=EntrypointTraceReadModel.storedMethods(endpoint);
        assertThat(routes).isEqualTo(List.of("/items/{id}",5));
        assertThat(verbs).isEqualTo(List.of("POST",false));
        assertThrows(UnsupportedOperationException.class,routes::clear);
        assertThrows(UnsupportedOperationException.class,verbs::clear);
        assertThat(EntrypointTraceReadModel.hasLiteralPattern(endpoint,"/items/1")).isFalse();
        assertThat(EntrypointTraceReadModel.hasLiteralPattern(endpoint,"/items/{id}")).isTrue();
        assertThat(EntrypointTraceReadModel.storedPatterns(method)).isEmpty();
        assertThat(EntrypointTraceReadModel.storedMethods(method)).isEmpty();
        var impact=new ServiceImpact();
        assertThat(impact.values(verbs,true)).containsExactly("POST");
        assertThat(impact.values(routes,false)).containsExactly("/items/{id}");
        assertThat(impact.unsupported).isEqualTo(2);
    }

    final Evidence evidence=new Evidence(OWNER,FILE,2,2,"port.go()","reason",HINT,EvidencePrecision.EXACT_RANGE);
    final Artifact method=new Artifact(ID,"java.method","m","go","p.Web#go()","method","",FILE,
            Map.of("testScope",false),OWNER,"artifacts-1",List.of(evidence));
    final Map<String,Object> hint=Map.of("targetPrecision","declaring-class-fallback",
            "resolutionStrategy","declaring-class-fallback",
            "candidateCount",0,"candidateIds",List.of(),"targetResolution","may","callKind","method",
            "invocationForm","direct","sourcePath",FILE);
    Link edge(String producer,Confidence confidence,Map<String,Object> flags,Evidence... proofs) {
        return new Link("hint",ID,TYPE,"calls",confidence,"fallback",flags,producer,"g",List.of(proofs));
    }
    boolean observed(Map<String,Object> flags) {
        return ServiceWalk.observation(edge(OWNER,HINT,flags,evidence),method);
    }
    void reject(String key,Object... mutations) {
        var missing=new HashMap<>(hint);
        missing.remove(key);
        assertThat(observed(missing)).as("missing %s",key).isFalse();
        for(var invalid:mutations) {
            var changed=new HashMap<>(hint);
            changed.put(key,invalid);
            assertThat(observed(changed)).as("%s = %s",key,invalid).isFalse();
        }
    }
    @Test void fallbackIsOnlyAnObservationUnderExactConditions() {
        assertThat(observed(hint)).isTrue();
        assertThat(observed(Map.of())).isFalse();
        reject("targetPrecision","exact-member","type","other",true,1);
        reject("resolutionStrategy","exact-member","type","other",true,1);
        reject("candidateCount",1,2,-1,"0",0.0,false);
        reject("candidateIds",List.of(TYPE),List.of("a","b"),"[]",0);
        reject("callKind","constructor","static","other",false);
        reject("invocationForm","lambda","indirect","reference",0);
        reject("targetResolution","must","unresolved","MAY",1);
        var conflict=new LinkedHashMap<>(hint);
        conflict.put("targetPrecision","other");
        conflict.put("resolutionStrategy","other");
        assertThat(observed(conflict)).isFalse();
        assertThat(ServiceWalk.observation(edge("stranger",HINT,hint,evidence),method)).isFalse();
        assertThat(ServiceWalk.observation(edge(OWNER,EXACT,hint,evidence),method)).isFalse();
        assertThat(ServiceWalk.observation(edge(OWNER,Confidence.INFERRED,hint,evidence),method)).isFalse();
        assertThat(ServiceWalk.observation(edge(OWNER,HINT,hint,evidence,evidence),method)).isFalse();
    }
    @Test void mergedEvidenceAndWrongPrecisionDoNotConfirmSites() {
        var other=new Evidence(OWNER,FILE,3,3,"port.find()","reason",HINT,EvidencePrecision.EXACT_RANGE);
        var first=edge(OWNER,HINT,hint,evidence);
        var second=edge(OWNER,HINT,hint,other);
        assertThat(ServiceWalk.observation(first,method)).isTrue();
        assertThat(ServiceWalk.observation(second,method)).isTrue();
        assertThat(ServiceWalk.observation(Link.merge(List.of(first,second)),method)).isFalse();
        assertThat(ServiceWalk.observation(Link.merge(List.of(second,first)),method)).isFalse();
        var coarse=new Evidence(OWNER,FILE,2,2,"port.go()","reason",HINT,EvidencePrecision.PARTIAL_LINE);
        var file=new Evidence(OWNER,FILE,null,null,"","reason",HINT,EvidencePrecision.FILE_LEVEL);
        var mixed=new Evidence(OWNER,FILE,2,2,"port.go()","reason",EXACT,EvidencePrecision.EXACT_RANGE);
        var stranger=new Evidence("other",FILE,2,2,"port.go()","reason",HINT,EvidencePrecision.EXACT_RANGE);
        for(var invalid:List.of(coarse,file,mixed,stranger)) {
            assertThat(ServiceWalk.observation(edge(OWNER,HINT,hint,invalid),method)).isFalse();
            assertThat(ServiceWalk.observation(edge(OWNER,HINT,hint,evidence,invalid),method)).isFalse();
        }
    }
    @Test void duplicateAndMixedInputsCannotWidenTheTrace() {
        var service=new AgentServicePaths(null,null,null,null,(route,verb)->{
            throw new AssertionError("unnecessary boundary call");
        },()->"never");
        var good=Map.<String,Object>of("route","/flow","verb","GET");
        for(String field:List.of("root","project","method","extra","maxBytes","limit","entrypoint",
                "cursor","scope","sourceRef","evidence","includeSource","token")) {
            var args=new HashMap<>(good);
            args.put(field,"bad");
            var reply=service.trace(args);
            assertThat(reply).containsEntry("status","error");
            assertThat(reply).containsEntry("error","invalid_request");
            assertThat(reply).doesNotContainKeys("paths","candidates","handler","generation");
            assertThat(reply.toString()).doesNotContain("bad");
        }
        for(String field:List.of("route","verb","evidencePaths")) {
            for(Object value:Arrays.asList(0,1,1.5,List.of(),Map.of(),null)) {
                var args=new HashMap<>(good);
                args.put(field,value);
                assertThat(service.trace(args)).containsEntry("error","invalid_request");
            }
        }
    }
    @Test void boundaryGenerationCheckedOnBothSides() {
        var answer=current(match);
        var reads=new java.util.concurrent.atomic.AtomicInteger();
        var trace=new AgentServicePaths(null,null,null,null,(route,verb)->{
            assertThat(route).isEqualTo("/flow");
            assertThat(verb).isEqualTo("GET");
            assertThat(reads.get()).isEqualTo(1);
            return answer;
        },()->{
            reads.incrementAndGet();
            return "g";
        });
        assertThat(trace.checked("g","/flow","GET")).isSameAs(answer);
        assertThat(reads.get()).isEqualTo(2);
        for(String fail:Arrays.asList(null,"","retired","next")) {
            var old=new AgentServicePaths(null,null,null,null,(r,v)->{throw new AssertionError();},()->fail);
            assertThrows(IllegalArgumentException.class,()->old.checked("g","/flow","GET"));
            reads.set(0);
            var next=new AgentServicePaths(null,null,null,null,(r,v)->answer,()->reads.getAndIncrement()==0?"g":fail);
            assertThrows(IllegalArgumentException.class,()->next.checked("g","/flow","GET"));
            assertThat(reads.get()).isEqualTo(2);
        }
    }

    private EntrypointCandidate ranked(String suffix,int rank,EntrypointCandidate c) {
        return new EntrypointCandidate(ENDPOINT+suffix,c.kind(),c.matchedString(),rank,"cost",c.httpMethods(),
                c.handler(),c.unresolvedReason());
    }
    @Test void uniqueLiteralRequiresCorroborationAndIgnoresOrder() {
        var exact=ranked("",0,match);
        var other=ranked("a",1,match);
        var last=ranked("b",1,match);
        for(var result:List.of(current(other,last,exact),current(exact,other,last),current(other,exact,last))) {
            var local=new ServicePage("/flow","GET",false,"g");
            assertThat(local.anchor(result,ENDPOINT::equals)).isEqualTo(exact);
            assertThat(local.limits).containsExactly("less_specific_anchors");
            assertThat(local.anchor(result,ENDPOINT::equals)).isEqualTo(exact);
        }
        var result=current(exact,other);
        assertThat(page.anchor(result)).isNull();
        assertThat(page.anchor(result,id->false)).isNull();
        assertThat(page.limits).containsExactly("multiple_anchors");
    }
    @Test void noFallbackWhenLiteralMissingTiedOrInvalid() {
        var exact=ranked("",0,match);
        var other=ranked("other",1,match);
        var weak=new TraceHop(ID,"java.method",LINK,OWNER,FILE,5,8,"reason",HINT);
        var wrong=new TraceHop(ID,"java.method","calls",OWNER,FILE,5,8,"reason",EXACT);
        for(var result:List.of(current(exact,ranked("tie",0,match)),current(exact,exact),
                current(exact,other,other),current(exact,ranked("neg",-1,match)),
                current(exact,ranked("xml",1,candidate("xml","/flow","GET",handler))),
                current(ranked("",2,match),other),
                current(ranked("",0,candidate(KIND,"/flow","POST",handler)),other),
                current(ranked("",0,candidate(KIND,"/flow",null,handler)),other),
                current(ranked("",0,candidate(KIND,"/other","GET",handler)),other),
                current(ranked("",0,candidate(KIND,"/flow","GET",weak)),other),
                current(ranked("",0,candidate(KIND,"/flow","GET",wrong)),other),
                current(ranked("",0,candidate(KIND,"/flow","GET",null)),other))) {
            var local=new ServicePage("/flow","GET",true,"g");
            assertThat(local.anchor(result,id->true)).isNull();
            assertThat(local.limits).containsExactly("multiple_anchors");
        }
        var q=candidate(KIND,"/{id}","GET",handler);
        var variable=new ServicePage("/{id}","GET",false,"g");
        assertThat(variable.anchor(current(ranked("",0,q),ranked("b",1,q)),id->true)).isNull();
        assertThat(variable.limits).containsExactly("multiple_anchors");
        var truncated=result(true,null,GenerationFreshnessState.CURRENT,exact,other);
        assertThat(page.anchor(truncated,id->true)).isNull();
        assertThat(page.limits).containsExactly("anchor_window");
    }
    @Test void requireUniqueGroupedHintAssignment() {
        var next=new Evidence(OWNER,FILE,3,3,"port.find()","reason",HINT,EvidencePrecision.EXACT_RANGE);
        var group=edge(OWNER,HINT,hint,evidence,next);
        var first=new ServiceSyntax.Use("port","p.Port",1,"go",2,6,false);
        var second=new ServiceSyntax.Use("port","p.Port",1,"find",3,6,false);
        var uses=List.of(first,second);
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",uses,List.of(group))).isTrue();
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",List.of(first),List.of(group))).isFalse();
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",List.of(first,second,second),List.of(group))).isFalse();
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",List.of(
                first,new ServiceSyntax.Use("other","p.Port",1,"find",3,6,false)),List.of(group))).isFalse();
        for(var bad:List.of(evidence,
                new Evidence(OWNER,FILE,3,4,"port.find()","reason",HINT,EvidencePrecision.EXACT_RANGE),
                new Evidence(OWNER,FILE,3,3,"port.load()","reason",HINT,EvidencePrecision.EXACT_RANGE),
                new Evidence(OWNER,FILE,3,3,"port.find()","reason",HINT,EvidencePrecision.PARTIAL_LINE),
                new Evidence(OWNER,"Other.java",3,3,"port.find()","reason",HINT,EvidencePrecision.EXACT_RANGE))) {
            var broken=edge(OWNER,HINT,hint,evidence,bad);
            assertThat(ServiceWalk.groupedHint(broken,method,"p.Port",uses,List.of(broken))).as(bad.toString()).isFalse();
        }
        var competing=new Link("other",ID,"java.method:p.Port#read()","calls",EXACT,"stored",
                Map.of(),OWNER,"g",List.of(next));
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",uses,List.of(group,competing))).isFalse();
        var sameType=edge(OWNER,HINT,hint,next);
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",uses,List.of(group,sameType))).isFalse();
        var span=edge(OWNER,HINT,hint,new Evidence(OWNER,FILE,1,4,"port.go()","reason",HINT,EvidencePrecision.EXACT_RANGE));
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",uses,List.of(group,span))).isFalse();
        var separate=edge(OWNER,HINT,hint,new Evidence(OWNER,FILE,4,4,"port.go()","reason",HINT,EvidencePrecision.EXACT_RANGE));
        assertThat(ServiceWalk.groupedHint(group,method,"p.Port",uses,List.of(group,separate))).isTrue();
        var many=new ArrayList<ServiceSyntax.Use>();
        var proofs=new ArrayList<Evidence>();
        for(int i=2;i<131;i++) {
            many.add(new ServiceSyntax.Use("port","p.Port",1,"go",i,6,false));
            proofs.add(new Evidence(OWNER,FILE,i,i,"port.go()","reason",HINT,EvidencePrecision.EXACT_RANGE));
        }
        var huge=edge(OWNER,HINT,hint,proofs.toArray(Evidence[]::new));
        assertThat(ServiceWalk.groupedHint(huge,method,"p.Port",many,List.of(huge))).isFalse();
    }
}
