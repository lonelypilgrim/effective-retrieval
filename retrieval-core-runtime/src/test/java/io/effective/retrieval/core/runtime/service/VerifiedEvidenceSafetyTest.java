package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import static io.effective.retrieval.core.runtime.service.VerifiedEvidenceTest.*;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VerifiedEvidenceSafetyTest {
    @TempDir Path root;
    Fixture f;

    @BeforeEach void publish() throws Exception {
        f=new Fixture(root);
    }

    private Map<String,Object> warm() {
        var first=f.page();
        assertThat(f.page()).isEqualTo(first);
        return first;
    }

    private void coldAgain(Map<String,Object> original) {
        int declarations=f.probe.declarations;
        int edges=f.probe.positive;
        assertThat(f.page()).isEqualTo(original);
        assertThat(f.probe.declarations).isEqualTo(declarations+1);
        assertThat(f.base.refs.evidenceWork().decodes).isOne();
        assertThat(f.probe.positive).isEqualTo(edges+2);
        assertThat(f.page()).isEqualTo(original);
        assertThat(f.probe.declarations).isEqualTo(declarations+1);
        assertThat(f.probe.positive).isEqualTo(edges+2);
    }

    @ParameterizedTest @ValueSource(strings={"A.java",MAIN})
    void restoredTimestampCannotHideAnEdit(String path) throws Exception {
        var original=warm();
        var file=root.resolve(path);
        var stamp=Files.getLastModifiedTime(file);
        var source=Files.readString(file);
        var length=Files.size(file);
        Files.writeString(file,source.replace("save","load"));
        Files.setLastModifiedTime(file,stamp);
        assertThat(Files.size(file)).isEqualTo(length);
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(stamp);
        f.refused();
        assertThat(f.fresh()).containsEntry("error","evidence_unavailable");
        Files.writeString(file,source);
        coldAgain(original);
    }

    @ParameterizedTest @ValueSource(strings={"A.java",MAIN})
    void removedFileRetiresAllProofs(String path) throws Exception {
        var original=warm();
        var file=root.resolve(path);
        var saved=Files.move(file,root.resolve("saved"));
        f.refused();
        assertThat(f.fresh()).containsEntry("error","evidence_unavailable");
        Files.move(saved,file);
        coldAgain(original);
    }

    @Test void sourceChangedAfterWarmDeclarationRead() throws Exception {
        var page=warm();
        var target=root.resolve("A.java");
        var text=Files.readString(target);
        f.probe.onEmpty=()->{
            try {
                Files.writeString(target,text.replace("save","load"));
            } catch(IOException ex) { throw new UncheckedIOException(ex); }
        };
        f.refused();
        assertThat(Files.readString(target)).contains("load");
        f.probe.onEmpty=()->{};
        Files.writeString(target,text);
        coldAgain(page);
    }

    @Test void failedProviderDiscardsEvenPreviouslyVerifiedProofs() {
        var page=warm();
        f.probe.onEmpty=()->{ throw new IllegalStateException("private"); };
        f.refused();
        f.probe.onEmpty=()->{};
        coldAgain(page);
    }

    @Test void sessionClearAndStaleGenerationAlwaysRestart() {
        var page=warm();
        f.base.refs.clear();
        coldAgain(page);
        f.args.put("generation","old");
        f.refused();
        f.args.put("generation",f.base.generation);
        coldAgain(page);
    }

    @ParameterizedTest @ValueSource(strings={"fact-cache.json.gz","graph-snapshot.json"})
    void sameLengthCorruptionAndRestoration(String name) throws Exception {
        var page=warm();
        var file=f.dir.resolve(name);
        var original=Files.readAllBytes(file);
        var broken=original.clone();
        broken[0]=0;
        Files.write(file,broken);
        f.refused();
        assertThat(f.fresh()).containsEntry("error","evidence_unavailable");
        Files.write(file,original);
        coldAgain(page);
    }

    @Test void byteIdenticalReplacementIsANewObservation() throws Exception {
        var page=warm();
        var graph=f.dir.resolve("graph-snapshot.json");
        var saved=Files.move(graph,f.dir.resolve("original"));
        Files.copy(saved,graph,StandardCopyOption.COPY_ATTRIBUTES);
        assertThat(Files.isSameFile(saved,graph)).isFalse();
        coldAgain(page);
        Files.move(saved,graph,StandardCopyOption.REPLACE_EXISTING);
        coldAgain(page);
    }

    @Test void validDifferentGraphUnderAcceptedGenerationStaysRejectedAfterClear() throws Exception {
        var page=warm();
        var edge=f.links.getFirst();
        f.links.set(0,new Link("changed",edge.sourceId(),edge.targetId(),
                edge.type(),edge.confidence(),edge.reason(),edge.fields(),edge.producer(),edge.generationId(),edge.evidence()));
        f.save();
        assertThat(f.fresh().toString()).contains("changed");
        f.refused();
        f.base.refs.clear();
        f.refused();
        f.links.set(0,edge);
        f.save();
        coldAgain(page);
    }

    @Test void publicationRaceDiscardsAllProvisionalWork() throws Exception {
        var original=f.fresh();
        var file=f.dir.resolve("graph-snapshot.json");
        var bytes=Files.readAllBytes(file);
        f.probe.onEmpty=()->{
            try {
                Files.writeString(file," ",StandardOpenOption.APPEND);
            } catch(IOException ex) { throw new UncheckedIOException(ex); }
        };
        f.refused();
        assertThat(Files.size(file)).isEqualTo(bytes.length+1);
        f.probe.onEmpty=()->{};
        Files.write(file,bytes);
        coldAgain(original);
    }

    private List<?> testLines(Map<String,Object> page) {
        return ((List<?>)page.get("sites")).stream().map(row->(Map<?,?>)row)
                .filter(row->TEST.equals(row.get("path"))).map(row->row.get("line")).toList();
    }

    @Test void reindexChangesGenerationAndRequiresFreshVerification() throws Exception {
        var prior=warm();
        var test=root.resolve(TEST);
        Files.writeString(test,Files.readString(test).replace("  A.save();","\n\n\n  A.save();"));
        var runtime=RetrievalRuntimeFactory.withPlugins(List.of()).create(root);
        try {
            runtime.indexProject(root);
        } finally {
            runtime.release();
        }
        f.base.generation=GenerationPublication.inspect(root).generation();
        assertThat(f.base.generation).isNotBlank().isNotEqualTo(prior.get("generation"));
        f.publish(3);
        var current=f.fresh();
        assertThat(testLines(prior)).isEqualTo(List.of(3));
        assertThat(testLines(current)).isEqualTo(List.of(6));
        assertThat(current).containsEntry("generation",f.base.generation);
        coldAgain(current);
    }

    @Test void concurrentFirstReadsShareOneSuccessfulVerification() throws Exception {
        var control=f.fresh();
        var gate=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(4)) {
            var reads=new ArrayList<Future<Map<String,Object>>>();
            for(int i=0;i<8;i++) reads.add(executor.submit(()->{
                gate.await();
                return f.callers.callers(f.args);
            }));
            gate.countDown();
            for(var read:reads) assertThat(read.get(30,TimeUnit.SECONDS)).isEqualTo(control);
        }
        assertThat(f.probe.empty).isEqualTo(8);
        assertThat(f.probe.declarations).isOne();
        assertThat(f.probe.positive).isEqualTo(2);
        assertThat(f.base.refs.size()).isZero();
    }

    @Test void inventoryPathBoundCountsUtf8Bytes() throws Exception {
        String exact="é".repeat(512);
        var entry=new FileFactCache.FileFactEntry(FileFactCache.contentHash(new byte[]{1}),
                List.of(),List.of(),List.of(),List.of());
        f.facts.put(exact,entry);
        f.save();
        var original=warm();
        assertThat(f.probe.declarations).isOne();
        f.base.refs.clear();
        f.facts.put(exact+"a",entry);
        f.save();
        var overflow=f.agent(f.probe,f.base.refs);
        for(int i=0;i<2;i++) {
            assertThat(overflow.callers(f.args)).isEqualTo(original).isEqualTo(f.fresh());
            assertThat(f.probe.declarations).isEqualTo(2+i);
            assertThat(f.probe.positive).isEqualTo(4+i*2);
            assertThat(f.base.refs.evidenceWork().decodes).isOne();
        }
    }

    @Test void rejectedBudgetCannotPublishOtherwiseValidResults() throws Exception {
        var file=root.resolve(TEST);
        Files.writeString(file,Files.readString(file).replace("A.save();","A.save(); //"+"x".repeat(1500)));
        var original=f.facts.get(TEST);
        f.facts.put(TEST,new FileFactCache.FileFactEntry(FileFactCache.contentHash(Files.readAllBytes(file)),
                original.materializedArtifacts(),original.rawLinks(),original.producerPluginIds(),original.artifactIds()));
        f.save();
        f.args.put("evidenceRole","test");
        f.args.put("maxBytes",1024);
        var refused=f.callers.callers(f.args);
        assertThat(refused).isEqualTo(f.fresh()).containsEntry("error","response_limit");
        assertThat(f.base.refs.evidenceWork().after).isEqualTo(2);
        assertThat(f.base.refs.size()).isZero();
        f.args.put("maxBytes",8192);
        var accepted=f.page();
        assertThat(accepted).containsEntry("roleCount",1);
        assertThat(f.base.refs.evidenceWork().decodes).isOne();
        assertThat(f.probe.declarations).isEqualTo(2);
        assertThat(f.probe.positive).isEqualTo(2);
        assertThat(f.page()).isEqualTo(accepted);
        assertThat(f.base.refs.evidenceWork().decodes).isZero();
        assertThat(f.probe.positive).isEqualTo(2);
    }

    @Test void inspectionMustMatchBothTypedViewAndExactCompressedStream() throws Exception {
        String gen=f.base.generation;
        var observed=FileVerification.inspect(root,gen);
        var view=new IncomingEvidence().typed(root,new CachingGraphSnapshotStore(),gen,false);
        view.require(root,gen,observed);
        var wrongGraph=new FileVerification.Publication(observed.pin(),observed.facts(),"other");
        var wrongFacts=new FileVerification.Publication(observed.pin(),"other",observed.graph());
        assertThatThrownBy(()->view.require(root,gen,wrongGraph)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->view.require(root,gen,wrongFacts)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->view.require(root.resolve("sub"),gen,observed)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->view.require(root,"other",observed)).isInstanceOf(IllegalArgumentException.class);
        var facts=FileFactCache.cachePath(f.dir);
        Files.write(facts,new byte[]{0},StandardOpenOption.APPEND);
        var memo=new VerifiedEvidence(new Object());
        assertThatThrownBy(()->memo.inventory(f.base.project,gen,observed,facts)).isInstanceOf(IllegalArgumentException.class);
        assertThat(memo.work.decodes).isOne();
        assertThat(memo.work.inventoryHits).isZero();
    }

    @Test void exactPathAndAggregateInventoryBoundaries() {
        var hashes=new HashMap<String,String>();
        var hash=FileFactCache.contentHash(new byte[]{0});
        for(int i=0;i<50_000;i++) hashes.put("p/"+i,hash);
        assertThat(VerifiedEvidence.fits(hashes)).isTrue();
        hashes.put("one-more",hash);
        assertThat(VerifiedEvidence.fits(hashes)).isFalse();
        hashes.clear();
        for(int i=0;i<8192;i++) hashes.put("é".repeat(510)+Integer.toString(1000+i),hash);
        assertThat(VerifiedEvidence.fits(hashes)).isTrue();
        hashes.put("x",hash);
        assertThat(VerifiedEvidence.fits(hashes)).isFalse();
        hashes.clear();
        hashes.put("x","invalid");
        assertThat(VerifiedEvidence.fits(hashes)).isFalse();
    }

    @Test void entriesShareOneLimitAndOverflowStillComputes() {
        var memo=new VerifiedEvidence(new Object());
        var provider=memo.wrap(f.probe);
        var fixture=new AgentCallersTest();
        String source="static void save() {}";
        for(int i=0;i<4095;i++) {
            var method=fixture.method("java.method:T"+i+"#save()","T.java",2);
            assertThat(provider.methodLine(method,source)).isEqualTo(2);
        }
        var caller=f.methods.get(3);
        var testEdge=f.links.stream().filter(e->e.sourceId().equals(caller.id())).findFirst().orElseThrow();
        var tokens=provider.invocations(caller,"a\nb\n  A.save();",f.methods.getFirst(),testEdge);
        assertThat(tokens).hasSize(1);
        assertThat(memo.eligible).isTrue();
        assertThat(provider.invocations(caller,"a\nb\n  A.save();",f.methods.getFirst(),testEdge)).isEqualTo(tokens);
        assertThat(f.probe.positive).isOne();
        assertThat(provider.methodLine(f.methods.getFirst(),source)).isEqualTo(2);
        assertThat(memo.eligible).isFalse();
        assertThat(provider.methodLine(f.methods.getFirst(),source)).isEqualTo(2);
        assertThat(f.probe.declarations).isEqualTo(4097);
    }

    @Test void copiedTokensAcrossTargetsShareOneLimit() {
        var memo=new VerifiedEvidence(new Object());
        var tokens=new ArrayList<Token>();
        for(int i=0;i<8192;i++) tokens.add(new Token(i,i+1,1));
        var delegate=new Probe() {
            public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
                positive++;
                return tokens;
            }
        };
        var provider=memo.wrap(delegate);
        var caller=f.methods.get(2);
        for(int i=0;i<2;i++) {
            var edge=f.links.get(i);
            var many=new Link(edge.id(),edge.sourceId(),edge.targetId(),edge.type(),
                    edge.confidence(),edge.reason(),edge.fields(),edge.producer(),edge.generationId(),
                    Collections.nCopies(8192,edge.evidence().getFirst()));
            assertThat(provider.invocations(caller,"",f.methods.get(i),many)).hasSize(8192);
            tokens.removeLast();
            assertThat(provider.invocations(caller,"",f.methods.get(i),many)).hasSize(8192);
            tokens.add(new Token(8191,8192,1));
        }
        assertThat(delegate.positive).isEqualTo(2);
        assertThat(memo.eligible).isTrue();
        tokens.subList(1,tokens.size()).clear();
        var edge=f.links.get(2);
        assertThat(provider.invocations(f.methods.get(3),"",f.methods.getFirst(),edge)).hasSize(1);
        assertThat(memo.eligible).isFalse();
        assertThat(provider.invocations(f.methods.get(3),"",f.methods.getFirst(),edge)).hasSize(1);
        assertThat(delegate.positive).isEqualTo(4);
    }

    @Test void methodAndProofIdentifiersCountBytes() {
        var fixture=new AgentCallersTest();
        var memo=new VerifiedEvidence(new Object());
        var provider=memo.wrap(f.probe);
        String id="java.method:"+"é".repeat(502)+"A#save()";
        assertThat(id.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(1024);
        for(int i=0;i<2;i++) {
            assertThat(provider.methodLine(fixture.method(id,"T.java",2),"static void save() {}")).isEqualTo(2);
        }
        assertThat(memo.eligible).isTrue();
        assertThat(f.probe.declarations).isOne();
        var longer=fixture.method(id.replace("A","AA"),"T.java",2);
        assertThat(provider.methodLine(longer,"static void save() {}")).isEqualTo(2);
        assertThat(memo.eligible).isFalse();
        var edges=new VerifiedEvidence(new Object());
        var wrapped=edges.wrap(new Probe() {
            public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
                return List.of(new Token(0,4,6));
            }
        });
        for(String proof:List.of("é".repeat(512),"é".repeat(512)+"a")) {
            var site=fixture.site(proof,0,4,6);
            assertThat(wrapped.invocations(site.caller(),AgentCallersTest.SRC,fixture.target().method(),site.edge()))
                    .containsExactly(site.token());
            assertThat(edges.eligible).isEqualTo(proof.length()==512);
        }
    }
}
