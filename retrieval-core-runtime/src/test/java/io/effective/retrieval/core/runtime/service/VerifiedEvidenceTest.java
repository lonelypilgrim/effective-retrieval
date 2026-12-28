package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VerifiedEvidenceTest {
    static final String A="java.method:p.A#save()", B="java.method:p.B#save()";
    static final String MAIN="JobController.java", TEST="JobTest.java", UNKNOWN="Other.java";
    @TempDir Path root;
    Fixture f;

    @BeforeEach void start() throws Exception {
        f=new Fixture(root);
    }

    static class Probe implements RetrievalPlugin,InvocationProvider {
        int declarations,positive,empty;
        Runnable onEmpty=()->{};
        int declarationLine=2;

        public PluginDescriptor descriptor() {
            return new PluginDescriptor("java-source","0.1.0",List.of(),List.of(),List.of("java.method"),
                    List.of("calls"),List.of(),List.of(),List.of(),List.of());
        }
        public int methodLine(Artifact method,String source) {
            declarations++;
            assertThat(source).contains("static void save()");
            return declarationLine;
        }
        public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
            assertThat(edge.sourceId()).isEqualTo(caller.id());
            assertThat(edge.targetId()).isEqualTo(target.id());
            if (caller.sourceLocation().equals(UNKNOWN)) {
                empty++;
                onEmpty.run();
                return List.of();
            }
            positive++;
            if (target.id().equals(B)) {
                assertThat(source.lines().toList().get(4)).isEqualTo(" B.save();");
                return List.of(new Token(0,5,4));
            }
            if (caller.sourceLocation().equals(TEST)) {
                int line=edge.evidence().getFirst().lineStart();
                assertThat(source.lines().toList().get(line-1)).startsWith("  A.save();");
                return List.of(new Token(0,line,5));
            }
            assertThat(source.lines().toList().subList(2,4)).containsExactly(" A.save(); A.save();"," A.save();");
            return List.of(new Token(0,3,4),new Token(1,3,14),new Token(2,4,4));
        }
    }

    static class Fixture {
        final GraphEvidenceTest base=new GraphEvidenceTest();
        final Probe probe=new Probe();
        final Map<String,Object> args=new HashMap<>();
        final AgentCallers callers;
        final Path dir;
        final Map<String,FileFactCache.FileFactEntry> facts=new HashMap<>();
        final List<Artifact> methods=new ArrayList<>();
        final List<Link> links=new ArrayList<>();

        Fixture(Path root) throws Exception {
            base.temp=root;
            base.start();
            dir=root.resolve(".effective-retrieval");
            callers=agent(probe,base.refs);
            args.putAll(Map.of("name","save","id",A,"generation",base.generation,
                    "verification","sites","evidenceRole","both"));
            publish();
        }

        void publish() throws Exception { publish(0); }

        void publish(int padding) throws Exception {
            methods.clear();
            links.clear();
            facts.clear();
            args.put("generation",base.generation);
            for(String name:List.of("A","B","JobController","JobTest","Other")) {
                boolean target=name.length()==1;
                String path=name+".java";
                String method=target?"save":"run";
                String qualified="p."+name+"#"+method+"()";
                String source="package p; class "+name+" {\n"+(target?" static void save() {}\n":
                        " void run() {\n"+switch(path) {
                            case MAIN -> " A.save(); A.save();\n A.save();\n B.save();\n";
                            case TEST -> "\n".repeat(padding)+"  A.save();\n";
                            default -> " A.save();\n";
                        }+" }\n")+"}\n";
                Files.writeString(base.root.resolve(path),source);
                var artifact=new Artifact("java.method:"+qualified,"java.method","p",method,qualified,"method","",
                        path,Map.of("testScope",path.equals(TEST)),"java-source",base.generation,List.of(proof(path,2)));
                methods.add(artifact);
                var outgoing=new ArrayList<Link>();
                if (!target) {
                    var evidence=path.equals(MAIN)?List.of(proof(path,3),proof(path,3),proof(path,4)):List.of(proof(path,path.equals(TEST)?3+padding:3));
                    outgoing.add(edge(artifact,A,evidence));
                    if (path.equals(MAIN)) outgoing.add(edge(artifact,B,List.of(proof(path,5))));
                    links.addAll(outgoing);
                }
                facts.put(path,new FileFactCache.FileFactEntry(FileFactCache.contentHash(Files.readAllBytes(base.root.resolve(path))),
                        List.of(artifact),outgoing,List.of("java-source"),List.of(artifact.id())));
            }
            save();
        }

        private Evidence proof(String path,int line) {
            return new Evidence("java-source",path,line,line,"save","source",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        }
        private Link edge(Artifact caller,String id,List<Evidence> evidence) {
            return new Link("shared",caller.id(),id,"calls",Confidence.INFERRED,"source",Map.of(),
                    "java-source",base.generation,evidence);
        }
        void save() throws Exception {
            var store=new CachingGraphSnapshotStore();
            var graph=dir.resolve("graph-snapshot.json");
            store.save(graph,store.build(base.generation,base.generation,methods,links));
            var header=new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,LuceneArtifactSearch.INDEX_SCHEMA_VERSION,
                    List.of("java-source"),"profile",base.generation);
            FileFactCache.save(dir,FileFactCache.of(header,facts,Map.of(),List.of("calls")));
            var receipt=dir.resolve("index-publication.json").toFile();
            var json=new ObjectMapper();
            var publication=(ObjectNode)json.readTree(receipt);
            publication.put("graphBytes",Files.size(graph));
            publication.put("cacheBytes",Files.size(FileFactCache.cachePath(dir)));
            json.writeValue(receipt,publication);
        }
        AgentCallers agent(Probe provider,AgentReferences refs) {
            return new AgentCallers(base.project,RetrievalRuntimeFactory.withPlugins(List.of(provider)),refs);
        }
        Map<String,Object> fresh() {
            var refs=new AgentReferences(new AgentLookup(base.project,null,null),null,true,true,System::nanoTime);
            var result=agent(new Probe(),refs).callers(args);
            assertThat(refs.size()).isZero();
            return result;
        }
        Map<String,Object> page() {
            var page=callers.callers(args);
            assertThat(page).doesNotContainKey("error").isEqualTo(fresh());
            assertThat(page.toString()).doesNotContain("sourceRef","fileRef");
            assertThat(base.refs.size()).isZero();
            return page;
        }
        void refused() {
            assertThat(callers.callers(args)).containsOnlyKeys("status","error","next")
                    .containsEntry("error","evidence_unavailable");
            assertThat(base.refs.size()).isZero();
        }
    }

    @Test void recomputeEveryPageFromDistinctPositions() {
        var cold=f.page();
        assertThat(cold).containsEntry("status","checked_sites").containsEntry("roleCount",4)
                .containsEntry("unresolvedCount",1).containsEntry("omittedCount",0).containsEntry("excludedCount",0);
        var rows=(List<?>)cold.get("sites");
        assertThat(rows.stream().map(item->{
            var row=(Map<?,?>)item;
            return List.of(row.get("path"),row.get("line"),row.get("column"),row.get("evidenceIndex"),row.get("proof"));
        }).toList()).isEqualTo(List.of(List.of(MAIN,3,4,0,"shared"),List.of(MAIN,3,14,1,"shared"),
                List.of(MAIN,4,4,2,"shared"),List.of(TEST,3,5,0,"shared")));
        assertThat(f.page()).isEqualTo(cold);
        assertThat(f.probe.declarations).isOne();
        assertThat(f.probe.positive).isEqualTo(2);
        assertThat(f.probe.empty).isEqualTo(2);
        f.args.put("known",List.of(Map.of("path",MAIN,"line",3,"column",4)));
        f.args.put("limit",1);
        var smaller=f.page();
        assertThat(smaller).containsEntry("excludedCount",1).containsEntry("omittedCount",2)
                .containsEntry("sites",List.of(rows.get(1))).containsEntry("truncated",true);
        f.args.put("evidenceRole","controller");
        assertThat(f.page()).containsEntry("roleCount",3).containsEntry("omittedCount",1);
        f.args.put("evidenceRole","test");
        assertThat(f.page()).containsEntry("sites",List.of(rows.getLast())).containsEntry("unresolvedCount",0);
        f.args.put("known",List.of(Map.of("path",TEST,"line",3,"column",5)));
        assertThat(f.page()).containsEntry("status","no_sites").containsEntry("excludedCount",1);
        assertThat(f.probe.declarations).isOne();
        assertThat(f.probe.positive).isEqualTo(2);
        assertThat(f.probe.empty).isEqualTo(4);
    }

    @Test void sameCallerAndProofButDifferentTargets() {
        var first=f.page();
        f.args.put("id",B);
        var second=f.page();
        assertThat(second).containsEntry("roleCount",1).containsEntry("unresolvedCount",0);
        var site=(Map<?,?>)((List<?>)second.get("sites")).getFirst();
        assertThat(site.get("line")).isEqualTo(5);
        assertThat(site.get("snippet")).isEqualTo(" B.save();");
        assertThat(f.page()).isEqualTo(second);
        f.args.put("id",A);
        assertThat(f.page()).isEqualTo(first);
        assertThat(f.probe.declarations).isEqualTo(2);
        assertThat(f.probe.positive).isEqualTo(3);
    }

    @ParameterizedTest @ValueSource(strings={TEST,UNKNOWN})
    void excludedAndUnresolvedFilesAreStillConsumed(String file) throws Exception {
        f.args.put("known",List.of(Map.of("path",TEST,"line",3,"column",5)));
        assertThat(f.page()).containsEntry("excludedCount",1).containsEntry("unresolvedCount",1);
        f.page();
        Files.writeString(root.resolve(file)," ",StandardOpenOption.APPEND);
        f.refused();
        assertThat(f.fresh()).containsEntry("error","evidence_unavailable");
    }

    @Test void noAuthorityAcrossAgentsOrModes() {
        var first=f.page();
        var ordinary=new HashMap<>(f.args);
        ordinary.remove("generation");
        ordinary.remove("evidenceRole");
        assertThat(f.callers.callers(ordinary)).containsEntry("checkedCount",4);
        assertThat(f.probe.declarations).isEqualTo(2);
        assertThat(f.probe.positive).isEqualTo(4);
        ordinary.put("verification","indexed");
        assertThat(f.callers.callers(ordinary)).containsEntry("edgeCount",3);
        assertThat(f.page()).isEqualTo(first);
        assertThat(f.probe.declarations).isEqualTo(2);
        var other=new Probe();
        other.declarationLine=1;
        var alternate=f.agent(other,f.base.refs).callers(f.args);
        assertThat(((Map<?,?>)alternate.get("target")).get("line")).isEqualTo(1);
        assertThat(other.positive).isEqualTo(2);
        assertThat(f.page()).isEqualTo(first);
        assertThat(f.probe.declarations).isEqualTo(3);
        assertThat(f.probe.positive).isEqualTo(6);
    }

    @Test void mismatchedReferencesCannotReadAnotherProject(@TempDir Path second) throws Exception {
        f.page();
        var other=new Fixture(second);
        var mixed=other.agent(other.probe,f.base.refs);
        assertThat(mixed.callers(f.args)).containsEntry("error","evidence_unavailable");
        assertThat(other.probe.declarations).isZero();
        assertThat(other.probe.positive).isZero();
    }

    @Test void changedExclusionsStillRecheckEveryConsumedFile() {
        f.page();
        var cold=f.base.refs.evidenceWork();
        assertThat(cold.decodes).isOne();
        assertThat(cold.declarations).isOne();
        assertThat(cold.invocations).isEqualTo(3);
        assertThat(cold.before).isEqualTo(4);
        assertThat(cold.after).isEqualTo(4);
        f.args.put("known",List.of(Map.of("path",TEST,"line",3,"column",5)));
        f.args.put("maxBytes",1024);
        var page=f.page();
        assertThat(page).containsEntry("excludedCount",1).containsEntry("truncated",true);
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(1024);
        var warm=f.base.refs.evidenceWork();
        assertThat(warm.before).isEqualTo(4);
        assertThat(warm.after).isEqualTo(4);
        assertThat(warm.inventoryHits).isOne();
        assertThat(warm.methodHits).isOne();
        assertThat(warm.edgeHits).isEqualTo(2);
        assertThat(warm.decodes).isZero();
        assertThat(warm.declarations).isZero();
        assertThat(warm.invocations).isOne();
        f.args.put("evidenceRole","test");
        assertThat(f.page()).containsEntry("status","no_sites");
        var onlyTests=f.base.refs.evidenceWork();
        assertThat(onlyTests.before).isEqualTo(2);
        assertThat(onlyTests.after).isEqualTo(2);
        assertThat(onlyTests.edgeHits).isOne();
        assertThat(onlyTests.invocations).isZero();
        assertThat(f.page()).containsEntry("status","no_sites");
        assertThat(f.base.refs.evidenceWork().methodHits).isOne();
    }
}
