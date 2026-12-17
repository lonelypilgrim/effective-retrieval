package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class BehaviorIndexTest {
    @TempDir Path temp;
    LocalEmbeddingsTest fixture=new LocalEmbeddingsTest();
    Path home,lease,active;
    BehaviorIndex index;
    BehaviorRefreshTest sample=new BehaviorRefreshTest();
    BehaviorRefreshTest.Count counter;
    AtomicBoolean stop=new AtomicBoolean();
    Runnable during=()->{};
    EmbeddingDocuments.Inventory inventory=new EmbeddingDocuments.Inventory(List.of(sample.a,sample.b),List.of());
    BehaviorIndex create(boolean partial,int threshold) {
        return new BehaviorIndex(fixture.session,home,partial,threshold,fixture.provider,
                tree->{during.run();return inventory;},check->{
                    counter=new BehaviorRefreshTest.Count();
                    return counter;
                });
    }
    @BeforeEach void setup() throws Exception {
        fixture.temp=temp;
        fixture.setup();
        fixture.index();
        home=Files.createDirectory(temp.toRealPath().resolve("store"));
        fixture.mode(home,"rwx------");
        lease=Files.createDirectory(home.resolve("policy")).resolve("grant.json");
        fixture.mode(lease.getParent(),"rwx------");
        Files.writeString(lease,Files.readString(fixture.grant).replace("indexed-java","indexed-java-cache"));
        fixture.mode(lease,"rw-------");
        active=home.resolve("vectors").resolve(BehaviorStore.ACTIVE);
        BehaviorStore.initialize(fixture.project,home);
        index=create(false,0);
    }
    @AfterEach void close(){fixture.close();}
    Map<String,Object> refresh() {return index.refresh(stop::get);}
    void fails(String code,org.junit.jupiter.api.function.Executable action) {
        var error=assertThrows(Failure.class,action);
        assertThat(error.getMessage()).isEqualTo(code);
        assertThat(error.getCause()).isNull();
        assertThat(error.toString()).doesNotContain(home.toString(),fixture.source.toString());
    }
    @Test void statusHasNoSideEffectsAndUnchangedRefreshDoesNotRewrite() throws Exception {
        fails("stale",index::status);
        assertThat(counter).isNull();
        assertThat(active).doesNotExist();
        var cold=refresh();
        assertThat(cold).containsEntry("encoded",2).containsEntry("reused",0);
        assertThat(cold).containsEntry("measured",2).containsEntry("switched",0);
        assertThat(cold).containsEntry("eligible",2).containsEntry("indexed",2);
        assertThat(cold).containsEntry("omitted",0).containsEntry("excluded",0);
        assertThat(cold).containsEntry("complete",true);
        assertThat(cold.toString()).doesNotContain(sample.full);
        var inode=Files.getAttribute(active,"unix:ino");
        counter=null;
        var status=index.status();
        assertThat(counter).isNull();
        assertThat(status).containsEntry("indexed",2).containsEntry("complete",true);
        assertThat(status).doesNotContainKeys("encoded","measured","reused");
        var again=refresh();
        assertThat(again).containsEntry("encoded",0).containsEntry("measured",0);
        assertThat(again).containsEntry("reused",2);
        assertThat(counter.sent).isEmpty();
        assertThat(Files.getAttribute(active,"unix:ino")).isEqualTo(inode);
    }
    @Test void changedGrantRevokesReadUntilRebuilt() throws Exception {
        refresh();
        var original=Files.readString(lease);
        var bytes=Files.readAllBytes(active);
        Files.delete(lease);
        fails("denied",index::status);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        Files.writeString(lease,original);
        fixture.mode(lease,"rw-------");
        fails("stale",index::status);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        assertThat(refresh()).containsEntry("encoded",2);
        assertThat(Files.readAllBytes(active)).isNotEqualTo(bytes);
        assertThat(index.status()).containsEntry("indexed",2);
    }
    @Test void withdrawalPurgesOnlyOnOperatorRefresh() throws Exception {
        refresh();
        Files.delete(lease);
        fails("denied",index::status);
        assertThat(active).exists();
        fails("denied",this::refresh);
        assertThat(active).doesNotExist();
        assertThat(home.resolve("vectors").resolve(BehaviorStore.MARKER)).exists();
        assertThat(fixture.session.valid()).isTrue();
    }
    @Test void livePolicyMismatchDoesNotPurge() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        var mismatch=create(true,0);
        fails("policy_mismatch",mismatch::status);
        fails("policy_mismatch",()->mismatch.refresh(stop::get));
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        assertThat(index.status()).containsEntry("indexed",2);
        var compact=create(false,8);
        fails("stale",compact::status);
        assertThat(compact.refresh(stop::get)).containsEntry("switched",1).containsEntry("encoded",2);
        fails("stale",index::status);
        assertThat(active).isRegularFile();
    }
    @Test void fileMutationFailsClosedWithoutImplicitRebuild() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        counter=null;
        Files.writeString(fixture.source,"class Fixture { void changed(){} }\n");
        fails("unavailable",index::status);
        assertThat(counter).isNull();
        fails("unavailable",this::refresh);
        assertThat(counter).isNull();
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        Files.delete(fixture.source);
        fails("unavailable",index::status);
        assertThat(counter).isNull();
    }
    @Test void alteredSourceDuringRefreshCannotReplaceActive() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        during=()->{
            try {Files.writeString(fixture.source,"changed");}
            catch(Exception e) {throw new AssertionError(e);}
        };
        fails("revoked",this::refresh);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        fails("unavailable",index::status);
    }
    @Test void revocationAtUseHasNoReadSideEffect() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        during=()->{
            try {Files.delete(lease);}
            catch(Exception e) {throw new AssertionError(e);}
        };
        fails("revoked",index::status);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        fails("denied",this::refresh);
        assertThat(active).doesNotExist();
    }
    @Test void cancellationAndBusyPreservePreviouslyValidStorage() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        stop.set(true);
        fails("cancelled",this::refresh);
        stop.set(false);
        BehaviorStore.locked(fixture.project,home,s->{
            fails("busy",index::status);
            fails("busy",this::refresh);
            return null;
        });
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        during=()->stop.set(true);
        fails("cancelled",this::refresh);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
    }
    @Test void corruptStateIsNeverAnImplicitRebuild() throws Exception {
        refresh();
        byte[] wrong=Files.readAllBytes(active);
        wrong[247]^=7;
        Files.write(active,wrong);
        counter=null;
        fails("invalid_cache",index::status);
        fails("invalid_cache",this::refresh);
        assertThat(counter).isNull();
        assertThat(Files.readAllBytes(active)).isEqualTo(wrong);
    }
    @Test void partialPolicyDisclosesExcludedAndOversized() throws Exception {
        Files.writeString(lease,Files.readString(lease).replace("indexed-java-cache","indexed-java-cache-partial"));
        index=create(true,0);
        var large=BehaviorRefreshTest.doc("c","z".repeat(8300));
        inventory=new EmbeddingDocuments.Inventory(List.of(sample.a,large),List.of("conflict"));
        var result=refresh();
        assertThat(result).containsEntry("eligible",2).containsEntry("indexed",1);
        assertThat(result).containsEntry("omitted",1).containsEntry("excluded",1);
        assertThat(result).containsEntry("complete",false);
        assertThat(index.status()).containsEntry("complete",false);
        assertThat(refresh()).containsEntry("encoded",0).containsEntry("reused",1);
        inventory=new EmbeddingDocuments.Inventory(List.of(sample.a),List.of("conflict"));
        fails("stale",index::status);
        assertThat(refresh()).containsEntry("complete",false).containsEntry("omitted",0);
        inventory=new EmbeddingDocuments.Inventory(List.of(sample.a),List.of());
        assertThat(refresh()).containsEntry("complete",true);
    }
    @Test void noOpPublicationNeedsNewPinButNoInference() throws Exception {
        var root=fixture.project;
        var before=BehaviorCommand.publication(root);
        var first=refresh();
        assertThat(before).isNotNull();
        var now=new java.util.concurrent.atomic.AtomicLong();
        var events=new ArrayList<Map<String,Object>>();
        BehaviorBatch.watch(now::get,()->now.get()>=6500,()->BehaviorCommand.publication(root),this::refresh,
                events::add,()->{
                    if(now.addAndGet(250)==2500) {
                        try {io.effective.retrieval.core.runtime.index.NoOpPublication.complete(root);}
                        catch(Exception failure) {throw new AssertionError(failure);}
                        assertThat(BehaviorCommand.publication(root)).isNotEqualTo(before);
                        fails("stale",index::status);
                    }
                });
        assertThat(events).hasSize(2);
        for(var result:events) {
            assertThat(result).containsEntry("generation",first.get("generation"));
            assertThat(result).containsEntry("measured",0).containsEntry("encoded",0).containsEntry("reused",2);
        }
        assertThat(index.status()).containsEntry("indexed",2);
    }
    @Test void unrelatedRootDriftAbortsButPreservesPriorGrant() throws Exception {
        refresh();
        var bytes=Files.readAllBytes(active);
        during=()->{
            try {Files.writeString(fixture.project.resolve("Added.java"),"class Added {}");}
            catch(Exception failure) {throw new AssertionError(failure);}
        };
        fails("revoked",this::refresh);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        during=()->{};
        fails("unavailable",index::status);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
    }
    @Test void withdrawnDuringRefreshPurges() {
        refresh();
        during=()->{
            try {Files.delete(lease);}
            catch(Exception failure) {throw new AssertionError(failure);}
        };
        fails("revoked",this::refresh);
        assertThat(active).doesNotExist();
    }
    @Test void changedGrantDuringRefreshWithdrawsPriorAuthorization() {
        refresh();
        during=()->{
            try {Files.writeString(lease,Files.readString(lease)+" ");}
            catch(Exception failure) {throw new AssertionError(failure);}
        };
        fails("revoked",this::refresh);
        assertThat(active).doesNotExist();
    }

    @Test void runtimeLeaseCanPurgeAfterWithdrawalWithoutWorkerOrGrant() throws Exception {
        refresh();
        assertThat(active).exists();
        Files.delete(lease);
        counter=null;
        fails("denied",index::status);
        assertThat(active).exists();
        var env=Map.of("EFFECTIVE_RETRIEVAL_ROOT",fixture.project.toString(),"ER_BEHAVIOR_HOME",home.toString());
        for(int i=0;i<2;i++) {
            var result=BehaviorCommand.run(new String[]{"purge"},env::get);
            assertThat(result).containsExactlyEntriesOf(Map.of("status","purged"));
            assertThat(counter).isNull();
            assertThat(lease).doesNotExist();
            assertThat(active).doesNotExist();
            assertThat(active.resolveSibling(BehaviorStore.PENDING)).doesNotExist();
            assertThat(active.resolveSibling(BehaviorStore.MARKER)).exists();
        }
    }

    @Test void qualifiedRuntimeSerializesReadersAndReleasesAfterCallbackFailure() {
        refresh();
        var rt=EmbeddingRuntime.current();
        fails("cancelled",()->rt.locked(fixture.project,home,store->{
            assertThat(store.load()).isNotNull();
            assertThat(store.binding()).startsWith("sha256:");
            fails("busy",index::status);
            fails("busy",this::refresh);
            throw new Failure("cancelled");
        }));
        assertThat(index.status()).containsEntry("complete",true);
        assertThat(refresh()).containsEntry("encoded",0).containsEntry("reused",2);
    }

    @Test void retainedAndForeignLeasesAreUnusableEvenAfterAnotherLock() {
        refresh();
        var runtime=EmbeddingRuntime.current();
        var retained=runtime.locked(fixture.project,home,store->{
            var snapshot=store.load();
            assertThat(snapshot).isNotNull();
            var other=java.util.concurrent.CompletableFuture.runAsync(()->{
                fails("invalid_store",store::binding);
                fails("invalid_store",store::load);
                fails("invalid_store",store::finishRead);
                fails("invalid_store",store::purge);
                fails("invalid_store",()->store.publish(snapshot,()->failCheck()));
            });
            other.get(5,java.util.concurrent.TimeUnit.SECONDS);
            return store;
        });
        fails("invalid_store",retained::load);
        fails("invalid_store",retained::binding);
        fails("invalid_store",retained::purge);
        fails("invalid_store",retained::finishRead);
        runtime.locked(fixture.project,home,current->{
            assertThat(current).isNotSameAs(retained);
            var snapshot=current.load();
            fails("invalid_store",()->retained.publish(snapshot,()->failCheck()));
            assertThat(current.binding()).startsWith("sha256:");
            assertThat(active).exists();
            return null;
        });
        assertThat(index.status()).containsEntry("complete",true);
    }
    private static void failCheck() {
        throw new AssertionError("expired lease reached publication");
    }

    @Test void cleanupFailureCannotHideRevocationFromRefresh() throws Exception {
        refresh();
        assertThat(active).exists();
        var closed=new java.util.concurrent.atomic.AtomicInteger();
        class FailingEncoder implements BehaviorRefresh.Encoder,AutoCloseable {
            public int count(String input) {
                try {Files.delete(lease);}
                catch(java.io.IOException problem) {throw new AssertionError(problem);}
                throw new Failure("revoked");
            }
            public List<LocalEmbeddings.Vector> encode(List<String> docs,List<Integer> sizes) {
                throw new AssertionError("revocation must stop encoding");
            }
            public void close() {
                closed.incrementAndGet();
                throw new Failure("unavailable");
            }
        }
        var changed=new BehaviorIndex(fixture.session,home,false,512,fixture.provider,
                tree->inventory,check->new FailingEncoder());
        fails("revoked",()->changed.refresh(stop::get));
        assertThat(closed.get()).isOne();
        assertThat(lease).doesNotExist();
        assertThat(active).doesNotExist();
        assertThat(active.resolveSibling(BehaviorStore.PENDING)).doesNotExist();
    }
}
