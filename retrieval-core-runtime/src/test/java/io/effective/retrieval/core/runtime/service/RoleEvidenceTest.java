package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static io.effective.retrieval.core.runtime.service.AgentCallersTest.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoleEvidenceTest {
    private final Map<String,Object> request=Map.of("name","save","id",ID,"verification","sites",
            "evidenceRole","both","generation","generation");
    private AgentReferences refs;
    private AgentCallers callers;

    private void publish(Path root) throws Exception {
        var fixture=new GraphEvidenceTest();
        fixture.temp=root;
        fixture.start();
        refs=fixture.refs;
        callers=new AgentCallers(fixture.project,RetrievalRuntimeFactory.withPlugins(List.of()),refs);
        assertThat(fixture.generation).isNotEqualTo(request.get("generation"));
    }

    private void invalid(Map<String,Object> args) {
        var result=callers.callers(args);
        assertThat(result).as(args.toString()).containsOnlyKeys("status","error","next");
        assertThat(result).containsEntry("error","invalid_request");
        assertThat(refs.size()).isZero();
    }

    @Test void onlyWellFormedRequestsCanReachPublicationChecks(@TempDir Path root) throws Exception {
        publish(root);
        for(String key:request.keySet()) {
            var args=new HashMap<>(request);
            args.remove(key);
            invalid(args);
            args.put(key,null);
            invalid(args);
            args.put(key,List.of(request.get(key)));
            invalid(args);
        }
        for(String key:List.of("scope","cursor","references","inline","indexedRoute","owner","signature","path","line","extra")) {
            var args=new HashMap<>(request);
            args.put(key,true);
            invalid(args);
        }
        for(var bad:List.of("java.method:p.Test#other()","java.method:p.Test#save(,)","save","java.method:#save()",
                "java.method:p.Test#save()\n","java.method:"+"x".repeat(1024)+"#save()")) {
            var args=new HashMap<>(request);
            args.put("id",bad);
            invalid(args);
        }
        for(var bad:List.of(" ","\u0001","x".repeat(1025),"\ud800")) {
            var args=new HashMap<>(request);
            args.put("generation",bad);
            invalid(args);
        }
        for(var pair:List.of(Map.entry("maxBytes",1023),Map.entry("maxBytes",32769),Map.entry("limit",0),
                Map.entry("limit",51),Map.entry("limit",1.5),Map.entry("maxBytes","1024"))) {
            var args=new HashMap<>(request);
            args.put(pair.getKey(),pair.getValue());
            invalid(args);
        }
        var unavailable=callers.callers(request);
        assertThat(unavailable).containsEntry("error","evidence_unavailable");
        assertThat(unavailable).doesNotContainKeys("sites","target");
        assertThat(refs.size()).isZero();
    }

    @Test void closedKnownTuples(@TempDir Path root) throws Exception {
        publish(root);
        var args=new HashMap<>(request);
        var tuple=new HashMap<String,Object>(Map.of("path",FILE,"line",4,"column",3));
        args.put("known",List.of(tuple));
        for(String key:List.copyOf(tuple.keySet())) {
            Object old=tuple.remove(key);
            invalid(args);
            tuple.put(key,null);
            invalid(args);
            tuple.put(key,old);
        }
        for(String key:List.of("column","line")) {
            Object old=tuple.get(key);
            for(Object bad:List.of(0,-1,1.5,"1",true,List.of(1),Long.MAX_VALUE)) {
                tuple.put(key,bad);
                invalid(args);
            }
            tuple.put(key,old);
        }
        tuple.put("id",ID);
        invalid(args);
        tuple.remove("id");
        for(String path:List.of("",".","..","/A","C:A","d:/a","a\\b","a/./b","a/../b","a//b","a/ ","a/",
                "a\tb","\u007f","a".repeat(1025),"\ud800")) {
            tuple.put("path",path);
            invalid(args);
        }
        for(Object bad:List.of("known",tuple,List.of(1),Collections.singletonList(null))) {
            args.put("known",bad);
            invalid(args);
        }
        args.put("known",null);
        invalid(args);
        args.put("known",List.of());
        assertThat(callers.callers(args)).containsEntry("error","evidence_unavailable");
    }

    private static final String PAYMENTS="package pay; public class Payments {\n public void save() {}\n}\n";

    private record SaveProvider() implements RetrievalPlugin,InvocationProvider {
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("java-source","0.1.0",List.of(),List.of(),List.of("java.method"),
                    List.of("calls"),List.of(),List.of(),List.of(),List.of());
        }
        public int methodLine(Artifact method,String source) {
            assertThat(method.id()).isEqualTo(ID);
            assertThat(source).isEqualTo(PAYMENTS);
            return 2;
        }
        public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
            assertThat(target.id()).isEqualTo(ID);
            assertThat(source.lines().toList().get(3)).isEqualTo("  save();");
            return List.of(new Token(0,4,3));
        }
    }

    private String publishMixedCalls(Path root) throws Exception {
        var fixture=new GraphEvidenceTest();
        fixture.temp=root;
        fixture.start();
        refs=fixture.refs;
        callers=new AgentCallers(fixture.project,RetrievalRuntimeFactory.withPlugins(List.of(new SaveProvider())),refs);
        var generation=fixture.generation;
        var methods=new ArrayList<Artifact>();
        var links=new ArrayList<Link>();
        var facts=new HashMap<String,FileFactCache.FileFactEntry>();
        for(String owner:List.of("pay.Payments","a.Service","b.PayController","c.PayController","d.PayTest")) {
            boolean target=owner.equals("pay.Payments");
            boolean test=owner.equals("d.PayTest");
            String path=(test?"src/test/java/":"src/main/java/")+owner.replace('.','/')+".java";
            String name=target?"save":"accept";
            String qualified=owner+"#"+name+"()";
            String source=target?PAYMENTS:"package "+owner.substring(0,owner.lastIndexOf('.'))+";\nclass "+owner.substring(owner.lastIndexOf('.')+1)
                    +" extends pay.Payments {\n void accept() {\n  save();\n }\n}\n";
            Files.createDirectories(root.resolve(path).getParent());
            Files.writeString(root.resolve(path),source);
            int line=target?2:3;
            var declaration=new Evidence("java-source",path,line,line,name,"source",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
            var method=new Artifact("java.method:"+qualified,"java.method","pay",name,qualified,"method","",path,
                    Map.of("testScope",test),"java-source","artifacts-1",List.of(declaration));
            methods.add(method);
            List<Link> outgoing=List.of();
            if(!target) {
                var proof=new Evidence("java-source",path,4,4,"save();","source",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
                outgoing=List.of(new Link("call-"+owner,method.id(),ID,"calls",Confidence.INFERRED,"source",
                        Map.of(),"java-source",generation,List.of(proof)));
                links.addAll(outgoing);
            }
            facts.put(path,new FileFactCache.FileFactEntry(FileFactCache.contentHash(Files.readAllBytes(root.resolve(path))),
                    List.of(method),outgoing,List.of("java-source"),List.of(method.id())));
        }
        var workspace=root.resolve(".effective-retrieval");
        var store=new CachingGraphSnapshotStore();
        store.save(workspace.resolve("graph-snapshot.json"),store.build(generation,generation,methods,links));
        var header=new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,LuceneArtifactSearch.INDEX_SCHEMA_VERSION,
                List.of("java-source"),"profile",generation);
        FileFactCache.save(workspace,FileFactCache.of(header,facts,Map.of(),List.of("calls")));
        // Keep the disposable publication receipt consistent with the fixture graph and facts.
        var receipt=workspace.resolve("index-publication.json");
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var publication=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(receipt.toFile());
        publication.put("graphBytes",Files.size(workspace.resolve("graph-snapshot.json")));
        publication.put("cacheBytes",Files.size(FileFactCache.cachePath(workspace)));
        json.writeValue(receipt.toFile(),publication);
        return generation;
    }

    @Test void knownControllerIsExcludedBeforeBoundingMixedRolesWithoutGrants(@TempDir Path root) throws Exception {
        var args=new HashMap<>(request);
        args.put("generation",publishMixedCalls(root));
        var known=Map.of("path","src/main/java/b/PayController.java","line",4,"column",3);
        args.put("known",List.of(known,known));
        var controller=List.of("java.method:c.PayController#accept()","src/main/java/c/PayController.java",4,3,false);
        var test=List.of("java.method:d.PayTest#accept()","src/test/java/d/PayTest.java",4,3,true);
        checkPage(args,"both",2,3,1,0,List.of(controller,test));
        checkPage(args,"both",1,3,1,1,List.of(controller));
        checkPage(args,"controller",1,2,1,0,List.of(controller));
        checkPage(args,"test",1,1,0,0,List.of(test));
    }

    private void checkPage(Map<String,Object> args,String role,int limit,int count,int excluded,int omitted,
                           List<? extends List<?>> expected) {
        args.put("evidenceRole",role);
        args.put("limit",limit);
        var page=callers.callers(args);
        assertThat(page).as(role).containsEntry("status","checked_sites").containsEntry("evidenceRole",role)
                .containsEntry("roleCount",count).containsEntry("excludedCount",excluded)
                .containsEntry("omittedCount",omitted).containsEntry("unresolvedCount",0)
                .containsEntry("truncated",omitted>0).containsEntry("coverage","open");
        var sites=(List<?>)page.get("sites");
        assertThat(count).isEqualTo(excluded+sites.size()+omitted);
        assertThat(sites.stream().map(item->{
            var row=(Map<?,?>)item;
            return List.of(row.get("caller"),row.get("path"),row.get("line"),row.get("column"),row.get("test"));
        }).toList()).isEqualTo(expected);
        assertThat(page.toString()).doesNotContain("sourceRef","fileRef");
        assertThat(refs.size()).isZero();
    }

    @Test void scopeBeforeVerificationAndDistinctTokenCounting(@TempDir Path root) throws Exception {
        var fixture=new IncomingEvidenceTest();
        fixture.root=root;
        fixture.publish();
        var store=new CachingGraphSnapshotStore();
        String generation="publication-2";
        var original=new IncomingEvidence().typed(fixture.root,store,generation,false);
        var target=original.artifact("java.method:demo.Ledger#post()");
        var caller=original.artifact("java.method:demo.LedgerTest#roundTrip()");
        var tree=new ReferenceTree(generation,"pin",Map.of(caller.sourceLocation(),"post();"));
        var provider=new InvocationProvider() {
            public int methodLine(Artifact method,String source) { return 1; }
            public List<Token> invocations(Artifact from,String source,Artifact to,Link edge) {
                assertThat(from).isEqualTo(caller);
                assertThat(to).isEqualTo(target);
                assertThat(source).isEqualTo("post();");
                return List.of(new Token(0,1,1),new Token(1,1,1));
            }
        };
        var checked=AgentCallers.verify(tree,original,provider,target,"tests");
        assertThat(checked.sites).hasSize(1);
        assertThat(checked.unresolved).isZero();
        var skipped=AgentCallers.verify(tree,original,null,target,"production");
        assertThat(skipped.sites).isEmpty();
        assertThat(skipped.unresolved).isZero();
        var unknown=new Artifact(caller.id(),caller.kind(),caller.module(),caller.name(),caller.qualifiedName(),
                caller.summary(),caller.searchableText(),caller.sourceLocation(),Map.of(),caller.producer(),
                caller.generationId(),caller.evidence());
        var edges=original.incoming(target.id(),"calls");
        store.save(root.resolve(".effective-retrieval/graph-snapshot.json"),
                store.build(generation,generation,List.of(unknown,target),edges));
        var view=new IncomingEvidence().typed(fixture.root,new CachingGraphSnapshotStore(),generation,false);
        for(String scope:List.of("tests","production","all")) {
            var result=AgentCallers.verify(tree,view,null,target,scope);
            assertThat(result.unresolved).as(scope).isEqualTo(2);
            assertThat(result.sites).isEmpty();
        }
    }
}
