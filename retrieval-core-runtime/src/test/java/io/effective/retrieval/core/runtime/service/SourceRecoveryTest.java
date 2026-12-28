package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class SourceRecoveryTest {
    final ServiceChangeTest t=new ServiceChangeTest();
    @TempDir Path root;
    @BeforeEach void setup() throws Exception {
        t.root=root;
        t.setup();
    }

    @Test void unavailableCapabilityCannotSilentlyDowngrade() throws Exception {
        var caller=t.caller("CartController",false);
        t.calls("direct",caller,t.implementation);
        t.publish();
        var graph=t.page();
        assertThat(graph).containsEntry("roleCount",1).doesNotContainKey("recovery");
        t.f.args.put("recoverFrom",List.of(caller.id()));
        t.refuses("evidence_unavailable");
        t.f.args.remove("recoverFrom");
        assertThat(t.page()).isEqualTo(graph);
    }

    @Test void selectorFailurePrecedesSourceReads() throws Exception {
        t.publish();
        Files.delete(root.resolve(t.implementation.sourceLocation()));
        for(Object invalid:List.of(List.of("java.method:p.A#()"),"A",List.of(1),List.of(),
                List.of("java.method:p.A#go()","java.method:p.A#go()"))) {
            t.f.args.put("recoverFrom",invalid);
            t.refuses("invalid_request");
        }
        assertThat(t.declarations).isEmpty();
        assertThat(t.checked).isEmpty();
        assertThat(t.annotated).isEmpty();
    }

    static final int FILE=512*1024;
    final List<Artifact> nominated=new ArrayList<>();
    final List<Artifact> targets=new ArrayList<>();
    int attempts;
    Runnable during=()->{};

    Artifact nominate(String name) throws Exception {
        var caller=t.caller(name,false);
        nominated.add(caller);
        return caller;
    }

    void publish() throws Exception {
        targets.add(t.implementation);
        t.f.args.put("recoverFrom",nominated.stream().map(Artifact::id).toList());
        t.agent=t.f.agent(new VerifiedEvidenceTest.Probe() {
            public int methodLine(Artifact method,String source) {
                assertThat(targets).contains(method);
                assertThat(source).contains("void save()");
                return 2;
            }
            public List<Observation> recover(Map<Artifact,String> callers,Map<Artifact,String> selected,
                                             java.util.function.Predicate<String> indexed) {
                attempts++;
                assertThat(callers.keySet()).containsExactlyInAnyOrderElementsOf(nominated);
                assertThat(selected.keySet()).containsExactlyInAnyOrderElementsOf(targets);
                for(var entry:callers.entrySet()) {
                    assertThat(indexed.test(entry.getKey().id())).isTrue();
                    assertThat(entry.getValue()).contains("void run()");
                }
                assertThat(selected.values()).allMatch(s->s.contains("void save()"));
                during.run();
                return List.of();
            }
        },t.f.base.refs);
        t.publish();
    }

    void pad(Artifact a,int bytes) throws Exception {
        Path file=root.resolve(a.sourceLocation());
        int extra=bytes-Math.toIntExact(Files.size(file));
        Files.writeString(file,"\r\n//東"+"x".repeat(extra-7),StandardOpenOption.APPEND);
        assertThat(Files.size(file)).isEqualTo(bytes);
    }

    @ParameterizedTest @ValueSource(ints={0,1})
    void rawUtf8BytesIncludeCrBeforeNormalization(int extra) throws Exception {
        pad(nominate("FileController"),FILE+extra);
        publish();
        if (extra==0) {
            assertThat(t.page()).containsEntry("status","no_sites");
            assertThat(attempts).isOne();
        } else {
            t.refuses("evidence_unavailable");
            assertThat(attempts).isZero();
        }
    }

    @ParameterizedTest @ValueSource(ints={0,1})
    void cumulativeBytesIncludeContractsAndCountRepeatedPathsOnce(int extra) throws Exception {
        var port=t.contract("Port");
        targets.add(port);
        var one=nominate("OneController");
        var two=nominate("TwoController");
        var shared=t.add("java.method","run","p.OneController#run(int)",one.sourceLocation(),Map.of("testScope",false),2);
        nominated.add(shared);
        pad(t.implementation,FILE);
        pad(port,FILE);
        pad(one,FILE);
        pad(two,FILE-128);
        var small=nominate("TinyController");
        pad(small,128+extra);
        publish();
        if (extra==0) {
            assertThat(t.page().get("recovery")).isEqualTo(Map.of("nominated",4,"unsupported",4,
                    "total",0,"omitted",0,"sites",List.of()));
            assertThat(attempts).isOne();
        } else {
            t.refuses("evidence_unavailable");
            assertThat(attempts).isZero();
        }
    }

    @Test void omittedOrUnselectedSourcesDoNotEnterRecovery() throws Exception {
        for(int i=0;i<8;i++) nominate("Page"+i+"Controller");
        var extra=t.caller("UnusedController",false);
        var ignored=t.declare("Other","java.interface",false);
        publish();
        Files.delete(root.resolve(extra.sourceLocation()));
        Files.delete(root.resolve(ignored.sourceLocation()));
        assertThat(t.page().get("recovery")).isEqualTo(Map.of("nominated",8,"unsupported",8,
                "total",0,"omitted",0,"sites",List.of()));
        assertThat(attempts).isOne();
        nominated.add(extra);
        t.f.args.put("recoverFrom",nominated.stream().map(Artifact::id).toList());
        t.refuses("invalid_request");
        assertThat(attempts).isOne();
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void duplicateFileClaimInvalidatesEitherEndOfObservation(boolean caller) throws Exception {
        var one=nominate("OneController");
        publish();
        String id=caller?one.id():t.implementation.id();
        var duplicate=new FileFactCache.FileFactEntry(FileFactCache.contentHash(new byte[]{1}),
                List.of(),List.of(),List.of("java-source"),List.of(id));
        t.f.facts.put("Duplicate.java",duplicate);
        t.f.save();
        t.refuses("evidence_unavailable");
        assertThat(attempts).isZero();
    }

    @Test void beforeAndAfterChecksStillApplyWithMemoizedDeclarations() throws Exception {
        var caller=nominate("WarmController");
        publish();
        var first=t.page();
        assertThat(t.page()).isEqualTo(first);
        assertThat(attempts).isEqualTo(2);
        during=()->{
            try { Files.writeString(root.resolve(caller.sourceLocation()),"class Changed {}"); }
            catch(java.io.IOException e) { throw new AssertionError(e); }
        };
        t.refuses("evidence_unavailable");
        assertThat(attempts).isEqualTo(3);
        t.refuses("evidence_unavailable");
        assertThat(attempts).isEqualTo(3);
    }

    @Test void changedAuthorizationBeforeAndDuringRead() throws Exception {
        var caller=nominate("AllowedController");
        boolean[] allowed={true};
        t.f.base.project=new AgentProject(root,p->new RetrievalStatus(t.generation,t.generation,"FRESH",
                List.of(),"SUCCEEDED",p.toString(),null,null,null,null,null,null,null),
                Map.of(),List.of("find_callers"),path->allowed[0] || !path.equals(caller.sourceLocation()),path->false);
        t.f.base.refs=new AgentReferences(new AgentLookup(t.f.base.project,null,null),null,true,true,System::nanoTime);
        publish();
        assertThat(t.page()).containsEntry("status","no_sites");
        allowed[0]=false;
        t.refuses("evidence_unavailable");
        assertThat(attempts).isOne();
        allowed[0]=true;
        during=()->allowed[0]=false;
        t.refuses("evidence_unavailable");
        assertThat(attempts).isEqualTo(2);
    }

    @Test void extraByteOnUnusedSelectedContractStillRefuses() throws Exception {
        var port=t.contract("Port");
        targets.add(port);
        nominate("OneController");
        pad(port,FILE+1);
        publish();
        t.refuses("evidence_unavailable");
        assertThat(attempts).isZero();
    }

    @Test void duplicateOwnerClaimCannotProveUniqueTargetEvenWithOneMethodId() throws Exception {
        nominate("OneController");
        publish();
        var duplicate=new FileFactCache.FileFactEntry(FileFactCache.contentHash(new byte[]{1}),
                List.of(),List.of(),List.of("java-source"),List.of("java.class:p.A"));
        t.f.facts.put("OtherA.java",duplicate);
        t.f.save();
        t.refuses("evidence_unavailable");
        assertThat(attempts).isZero();
    }
}
