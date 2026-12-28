package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import static io.effective.retrieval.core.runtime.service.VerificationPhase.*;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class VerificationPhaseTest {
    @TempDir Path temp;
    private final GraphEvidenceTest fixture=new GraphEvidenceTest();
    private final AgentReferences.Producer ok=(tree,pending)->Map.of("status","ok");

    @BeforeEach void setup() throws Exception {
        fixture.temp=temp;
        fixture.start();
    }

    private static Map<String,Object> unavailable() {
        return Map.of("status","error","error","evidence_unavailable","next",
                "Narrow the request. Check the Linux source tree, native access and index freshness.");
    }

    private static void bytes(Map<String,Object> actual,Map<String,Object> expected) {
        assertThat(actual).isEqualTo(expected);
        assertThat(ResponseJson.toJsonRaw(actual)).isEqualTo(ResponseJson.toJsonRaw(expected));
    }

    private void refused(VerificationPhase phase, AgentReferences.Producer render) {
        var result=fixture.refs.observed(4096,null,render);
        assertThat(result.refusal()).isEqualTo(phase);
        bytes(result.answer(),unavailable());
        assertThat(fixture.refs.size()).isZero();
    }

    @Test void publicBytes() {
        var selector=fixture.refs.observed(4096,"absent",ok);
        assertThat(selector.refusal()).isEqualTo(SELECTOR);
        var stale=Map.<String,Object>of("status","error","error","stale_reference",
                "next","Repeat the selection in this session and use the displayed role.");
        bytes(selector.answer(),stale);
        bytes(fixture.refs.verified(4096,"absent",ok),stale);
        var budget=fixture.refs.observed(1,null,ok);
        assertThat(budget.refusal()).isEqualTo(BUDGET);
        var overflow=Map.<String,Object>of("status","error","error","increase_max_bytes",
                "next","Increase maxBytes to 32768 or narrow the query and read the file directly.");
        bytes(budget.answer(),overflow);
        bytes(fixture.refs.verified(1,ok),overflow);
        bytes(fixture.refs.verified(4096,ok),Map.of("status","ok"));
        bytes(fixture.refs.verified(4096,(tree,pending)->{ throw new IOException("private"); }),unavailable());
    }

    @Test void freshRequest() {
        var failure=fixture.refs.observed(4096,null,(tree,pending)->{
            pending.attach(new HashMap<>(),new AgentReferences.Anchor("A.java",1,"declaration","id",1));
            throw new IOException("private source path");
        });
        bytes(failure.answer(),unavailable());
        assertThat(fixture.refs.size()).isZero();
        var fresh=fixture.refs.observed(4096,null,ok);
        assertThat(fresh.refusal()).isNull();
        assertThat(failure.refusal()).isEqualTo(PROOF);
        bytes(fresh.answer(),Map.of("status","ok"));
    }

    @Test void expiredLoader() {
        var saved=new AtomicReference<ReferenceTree>();
        var result=fixture.refs.observed(4096,null,(tree,pending)->{
            saved.set(tree);
            assertThat(tree.sources()).isEmpty();
            assertThat(tree.excluded()).isZero();
            String text=tree.required("A.java");
            assertThat(text).isEqualTo("class A {}");
            assertThat(tree.required("A.java")).isSameAs(text);
            return Map.of("status","ok");
        });
        assertThatThrownBy(()->saved.get().required("A.java")).isInstanceOf(IllegalArgumentException.class);
        assertThat(saved.get().sources()).isEmpty();
        assertThat(result.refusal()).isNull();
        bytes(result.answer(),Map.of("status","ok"));
    }

    @Test void readBeforeProof() {
        for(boolean later:new boolean[]{true,false}) {
            refused(READ,(tree,pending)->{
                assertThatThrownBy(()->tree.required("missing.java")).isInstanceOf(IllegalArgumentException.class);
                if(later) throw new IOException("private");
                return Map.of("status","ok");
            });
        }
    }

    @Test void mutationDuringCallback() {
        refused(SEAL,(tree,pending)->{
            Files.writeString(fixture.file,"class Changed {}");
            return Map.of("status","ok");
        });
    }

    @Test void closeWriteEventWithoutChangingPin() {
        refused(FINAL_GUARD,(tree,pending)->{
            try(var ignored=Files.newOutputStream(fixture.file,StandardOpenOption.WRITE)) {
                assertThat(tree.required("A.java")).isEqualTo("class A {}");
            }
            return Map.of("status","ok");
        });
    }

    @Test void noPublication() throws Exception {
        Files.delete(temp.resolve(".effective-retrieval/index-publication.json"));
        refused(PUBLICATION,ok);
    }

    @Test void staleGeneration() {
        fixture.generation="different";
        refused(GENERATION,ok);
    }

    @Test void guardSetup() throws Exception {
        var moved=temp.resolveSibling(temp.getFileName()+"-moved");
        Files.move(temp,moved);
        try {
            refused(GUARD,ok);
        } finally {
            Files.move(moved,temp);
        }
    }

    @Test void inventoryTraversal() throws Exception {
        Files.createSymbolicLink(temp.resolve("alias.java"),Path.of("A.java"));
        refused(INVENTORY,ok);
    }

    @Test void badScannedSource() throws Exception {
        Files.createLink(temp.resolve(".second"),fixture.file);
        refused(READ,ok);
    }

    @Test void changedContents() throws Exception {
        Files.writeString(fixture.file,"class B {}");
        refused(MISMATCH,ok);
    }

    @Test void grantFailure() {
        fixture.refs=new AgentReferences(new AgentLookup(fixture.project,null,null),null,true,true,
                ()->{throw new IllegalStateException("private");});
        refused(COMPLETION,(tree,pending)->{
            pending.attach(new HashMap<>(),new AgentReferences.Anchor("A.java",1,"declaration","id",1));
            return Map.of("status","ok");
        });
    }

    @Test @EnabledIfSystemProperty(named="er.refusal.probe",matches="true")
    void cohorts() throws Exception {
        for(int workers:new int[]{0,4}) cohort(workers);
    }

    private void cohort(int workers) throws Exception {
        var counters=new AtomicLongArray(workers);
        var running=new AtomicBoolean(true);
        var active=new CountDownLatch(workers);
        var threads=new ArrayList<Thread>();
        var normal=new EnumMap<VerificationPhase,Integer>(VerificationPhase.class);
        var inconclusive=new EnumMap<VerificationPhase,Integer>(VerificationPhase.class);
        int confirmed=0;
        try {
            for(int i=0;i<workers;i++) {
                int index=i;
                threads.add(Thread.ofPlatform().daemon().start(()->{
                    active.countDown();
                    long value=1;
                    while(running.get()) {
                        for(int j=0;j<2048;j++) value=Long.rotateLeft(value+j,17);
                        if(value==0) Thread.onSpinWait();
                        counters.incrementAndGet(index);
                    }
                }));
            }
            assertThat(active.await(5,TimeUnit.SECONDS)).isTrue();
            for(int i=0;i<20;i++) {
                assertThat(Thread.currentThread().isInterrupted()).isFalse();
                var test=new GraphEvidenceTest();
                test.temp=Files.createTempDirectory(temp,"generated");
                test.start();
                long[] before=new long[workers];
                for(int j=0;j<workers;j++) before[j]=counters.get(j);
                var saved=new AtomicReference<ReferenceTree>();
                var result=test.refs.observed(4096,null,(tree,pending)->{
                    saved.set(tree);
                    assertThat(tree.sources()).isEmpty();
                    assertThat(tree.excluded()).isZero();
                    String text=tree.required("A.java");
                    assertThat(text).isEqualTo("class A {}");
                    assertThat(tree.required("A.java")).isSameAs(text);
                    return Map.of("status","ok");
                });
                if(result.refusal()!=null) {
                    bytes(result.answer(),unavailable());
                    normal.merge(result.refusal(),1,Integer::sum);
                } else {
                    bytes(result.answer(),Map.of("status","ok"));
                    assertThatThrownBy(()->saved.get().required("A.java")).isInstanceOf(IllegalArgumentException.class);
                    assertThat(saved.get().sources()).isEmpty();
                }
                Files.writeString(test.file,"class B {}");
                var stale=test.refs.observed(4096,null,(tree,pending)->{
                    throw new AssertionError("stale source reached producer");
                });
                assertThat(stale.refusal()).isNotNull();
                bytes(stale.answer(),unavailable());
                assertThat(Thread.currentThread().isInterrupted()).isFalse();
                if(stale.refusal()==MISMATCH && result.refusal()==null) confirmed++;
                else inconclusive.merge(stale.refusal(),1,Integer::sum);
                for(int j=0;j<workers;j++) {
                    assertThat(threads.get(j).isAlive()).isTrue();
                    assertThat(counters.get(j)).isGreaterThan(before[j]);
                }
            }
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
            System.out.printf("workers=%d attempts=20 unexpected=%s confirmed=%d inconclusive=%s%n",
                    workers,normal,confirmed,inconclusive);
            assertThat(normal).isEmpty();
            assertThat(inconclusive).isEmpty();
            assertThat(confirmed).isEqualTo(20);
        } finally {
            running.set(false);
            for(var thread:threads) {
                thread.join(5000);
                assertThat(thread.isAlive()).isFalse();
            }
        }
    }
}
