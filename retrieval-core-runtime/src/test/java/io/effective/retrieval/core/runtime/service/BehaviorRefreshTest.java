package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.effective.retrieval.core.runtime.service.LocalEmbeddings.hash;
import static io.effective.retrieval.core.runtime.service.BehaviorSnapshotTest.vector;

class BehaviorRefreshTest {
    static class Count implements BehaviorRefresh.Encoder {
        List<String> measured=new ArrayList<>();
        List<String> sent=new ArrayList<>();
        Map<String,Integer> override=new HashMap<>();
        int calls;
        public int count(String text) {
            measured.add(text);
            return override.getOrDefault(text,text.length());
        }
        public List<Vector> encode(List<String> inputs,List<Integer> counts) {
            assertThat(inputs).isNotEmpty();
            calls++;
            var result=new ArrayList<Vector>();
            for(int i=0;i<inputs.size();i++) {
                var input=inputs.get(i);
                assertThat(measured).contains(input);
                int tokens=override.getOrDefault(input,input.length());
                assertThat(counts.get(i)).isEqualTo(tokens);
                assertThat(tokens).isBetween(1,8192);
                sent.add(input);
                result.add(vector(tokens,Math.floorMod(input.hashCode(),1024)));
            }
            return result;
        }
    }
    final String full="long method body";
    final Document a=doc("a",full);
    final Document b=doc("b","short");
    int threshold;
    boolean partial;
    String grant=hash("lease"),space=hash("model"),query=hash("prompt"),pin=hash("pin");
    List<String> excluded=List.of();
    Count count;
    BehaviorRefresh plan(Document... rows) {
        return new BehaviorRefresh(grant,space,query,pin,threshold,partial,new Inventory(List.of(rows),excluded));
    }
    static Document doc(String name,String text) {
        return new Document("java.method:demo.A#"+name+"()","A.java",3,5,text,name+"()");
    }
    BehaviorRefresh.Change run(BehaviorSnapshot prior,Document... docs) {
        count=new Count();
        var result=plan(docs).build(prior,count,()->{});
        plan(docs).validate(result.snapshot());
        assertThat(result.encoded()).isEqualTo(count.sent.size());
        assertThat(result.measured()).isEqualTo(count.measured.size());
        assertThat(count.calls).isEqualTo(count.sent.isEmpty()?0:1);
        return result;
    }
    void stale(BehaviorSnapshot snap,Document... docs) {
        var error=assertThrows(Failure.class,()->plan(docs).validate(snap));
        assertThat(error.getMessage()).isEqualTo("stale");
    }
    @Test void unchangedAndRelocatedNeedNoTokenization() {
        var first=run(null,a,b);
        assertThat(first.encoded()).isEqualTo(2);
        assertThat(first.measured()).isEqualTo(2);
        assertThat(first.reused()).isZero();
        assertThat(count.sent).containsExactly(full,"short");
        var stored=BehaviorSnapshot.decode(first.snapshot().encode());
        var same=run(stored,a,b);
        assertThat(same.measured()).isZero();
        assertThat(same.reused()).isEqualTo(2);
        assertThat(same.encoded()).isZero();
        assertThat(same.snapshot().encode()).isEqualTo(stored.encode());
        var moved=new Document(a.id(),a.path(),4,6,a.text(),a.compact());
        stale(stored,moved,b);
        pin=hash("new generation");
        stale(stored,a,b);
        var relocated=run(stored,moved,b);
        assertThat(relocated.encoded()).isZero();
        assertThat(relocated.reused()).isEqualTo(2);
        assertThat(relocated.measured()).isZero();
        assertThat(relocated.snapshot().inventory()).isNotEqualTo(stored.inventory());
    }
    @Test void editOneAndRemove() {
        var old=run(null,a,b).snapshot();
        var edit=doc("a","new method body");
        stale(old,edit,b);
        var change=run(old,edit,b);
        assertThat(change.encoded()).isOne();
        assertThat(change.reused()).isOne();
        assertThat(count.measured).containsExactly(edit.text());
        assertThat(count.sent).containsExactly(edit.text());
        var clean=run(null,edit,b);
        assertThat(change.snapshot().encode()).isEqualTo(clean.snapshot().encode());
        var delete=run(change.snapshot(),edit);
        assertThat(delete.measured()).isZero();
        assertThat(delete.encoded()).isZero();
        assertThat(delete.reused()).isOne();
        assertThat(delete.snapshot().entries()).hasSize(1);
        stale(change.snapshot(),edit);
        stale(delete.snapshot(),edit,b);
        assertThat(run(delete.snapshot(),edit,b).encoded()).isOne();
    }
    @Test void renamedIdentityWithIdenticalBytesMustEncode() {
        var old=run(null,a).snapshot();
        var renamed=doc("renamed",a.text());
        var change=run(old,renamed);
        assertThat(change.measured()).isOne();
        assertThat(change.reused()).isZero();
        assertThat(count.sent).containsExactly(a.text());
        assertThat(change.snapshot().entries().getFirst().key()).isEqualTo(hash(renamed.id()));
        stale(old,renamed);
    }
    @Test void tokenizerPolicyGrantAndRoleChangesCannotBorrowMeasurements() {
        var old=run(null,a,b).snapshot();
        space=hash("other revision");
        stale(old,a,b);
        assertThat(run(old,a,b).measured()).isEqualTo(2);
        assertThat(count.sent).containsExactly(full,"short");
        space=hash("model");
        grant=hash("replacement");
        stale(old,a,b);
        assertThat(run(old,a,b).encoded()).isEqualTo(2);
        grant=hash("lease");
        query=hash("new prompt");
        stale(old,a,b);
        assertThat(run(old,a,b).measured()).isEqualTo(2);
        query=hash("prompt");
        threshold=1024;
        stale(old,a,b);
        assertThat(run(old,a,b).measured()).isEqualTo(2);
        threshold=0;
        partial=true;
        stale(old,a,b);
        assertThat(run(old,a,b).reused()).isZero();
    }
    @Test void thresholdIsExclusiveAndSeparateFromWindow() {
        threshold=b.text().length();
        var first=run(null,a,b);
        assertThat(first.measured()).isEqualTo(3);
        assertThat(count.measured).containsExactly(a.text(),a.compact(),b.text());
        assertThat(count.sent).containsExactly(a.compact(),b.text());
        assertThat(first.switched()).isOne();
        assertThat(first.omitted()).isZero();
        assertThat(first.snapshot().entries().getFirst().switched()).isTrue();
        assertThat(first.snapshot().entries().getLast().switched()).isFalse();
        var old=first.snapshot();
        var repeat=run(old,a,b);
        assertThat(repeat.measured()).isZero();
        assertThat(repeat.switched()).isOne();
        assertThat(repeat.reused()).isEqualTo(2);
        var edit=doc("a","new lengthy method");
        var changed=run(old,edit,b);
        assertThat(changed.encoded()).isZero();
        assertThat(changed.reused()).isEqualTo(2);
        assertThat(count.measured).containsExactly(edit.text(),edit.compact());
        stale(old,edit,b);
        var shorter=doc("a","tiny");
        var shortened=run(old,shorter,b);
        assertThat(shortened.switched()).isZero();
        assertThat(shortened.encoded()).isOne();
        assertThat(count.sent).containsExactly("tiny");
    }
    @Test void strictChecksAllBeforeEncodingAndPartialOmitsOnlyOversize() {
        var longDoc=doc("c","x".repeat(8193));
        var fits=doc("d","y".repeat(8192));
        var failure=assertThrows(Failure.class,()->run(null,a,fits,longDoc));
        assertThat(failure.getMessage()).isEqualTo("input_limit");
        assertThat(count.sent).isEmpty();
        assertThat(count.calls).isZero();
        partial=true;
        var change=run(null,a,fits,longDoc);
        assertThat(change.omitted()).isOne();
        assertThat(change.encoded()).isEqualTo(2);
        assertThat(count.sent).containsExactly(full,fits.text());
        assertThat(change.snapshot().entries().getLast().vector()).isNull();
        assertThat(change.snapshot().entries().getLast().tokens()).isEqualTo(8193);
        var repeated=run(change.snapshot(),a,fits,longDoc);
        assertThat(repeated.omitted()).isOne();
        assertThat(repeated.measured()).isZero();
        assertThat(repeated.reused()).isEqualTo(2);
        assertThat(repeated.encoded()).isZero();
        var repaired=doc("c","fits");
        stale(change.snapshot(),a,fits,repaired);
        var newSnapshot=run(change.snapshot(),a,fits,repaired);
        assertThat(newSnapshot.encoded()).isOne();
        assertThat(newSnapshot.omitted()).isZero();
        assertThat(count.sent).containsExactly("fits");
    }
    @Test void signatureMayAlsoBeTooLong() {
        threshold=5;
        var bad=new Document(a.id(),a.path(),1,2,full,"s".repeat(8200));
        assertThrows(Failure.class,()->run(null,b,bad));
        assertThat(count.calls).isZero();
        partial=true;
        var result=run(null,b,bad);
        assertThat(result.omitted()).isOne();
        assertThat(result.switched()).isOne();
        assertThat(result.encoded()).isOne();
        assertThat(count.sent).containsExactly(b.text());
        assertThrows(Failure.class,()->run(null,bad));
        assertThat(count.sent).isEmpty();
        assertThrows(Failure.class,()->run(null));
    }
    @Test void measurementIsAuthoritativeEvenWhenLengthDisagrees() {
        var fake=new Count();
        fake.override.put("short",8193);
        partial=true;
        var result=plan(a,b).build(null,fake,()->{});
        assertThat(result.omitted()).isOne();
        assertThat(fake.sent).containsExactly(full);
        var other=new Count();
        other.override.put(full,1);
        threshold=1;
        var tiny=plan(a).build(null,other,()->{});
        assertThat(tiny.switched()).isZero();
        assertThat(other.sent).containsExactly(full);
        assertThat(tiny.snapshot().entries().getFirst().tokens()).isOne();
    }
    @Test void excludedAndOmittedRowsMatterForBinding() {
        var old=run(null,a,b).snapshot();
        excluded=List.of("x");
        stale(old,a,b);
        var refresh=run(old,a,b);
        assertThat(refresh.encoded()).isZero();
        assertThat(refresh.reused()).isEqualTo(2);
        excluded=List.of("y");
        stale(refresh.snapshot(),a,b);
        stale(refresh.snapshot(),b,a);
        stale(refresh.snapshot(),a);
    }
    @Test void cancellationInPreflightNeverEncodes() {
        var fake=new Count();
        var failure=assertThrows(Failure.class,()->plan(a,b).build(null,fake,()->{
            if(!fake.measured.isEmpty()) throw new Failure("cancelled");
        }));
        assertThat(failure.getMessage()).isEqualTo("cancelled");
        assertThat(fake.calls).isZero();
    }
    @Test void cancellationFollowingInferenceNeverPublishes() {
        var fake=new Count();
        var failure=assertThrows(Failure.class,()->plan(a,b).build(null,fake,()->{
            if(fake.calls>0) throw new Failure("revoked");
        }));
        assertThat(failure.getMessage()).isEqualTo("revoked");
        assertThat(fake.calls).isOne();
        assertThat(fake.sent).containsExactly(full,b.text());
    }
}
