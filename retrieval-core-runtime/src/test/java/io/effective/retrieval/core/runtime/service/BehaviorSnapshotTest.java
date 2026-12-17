package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.BehaviorSnapshot.Entry;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import java.nio.*;
import java.util.*;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.effective.retrieval.core.runtime.service.LocalEmbeddings.hash;

class BehaviorSnapshotTest {
    static final String AUTH=hash("grant-private");
    static final String POLICY=hash("profile-private");
    static final String QUERY=hash("prefix-private");
    static final String INVENTORY=hash("unpublished");
    static final String OWNER="Secret/Demo.java";
    static final int ROW=4+32+128+4;
    static final int DATA=ROW+3*32+9;
    static Vector vector(int n,int position) {
        var values=new float[1024];
        values[position]=1;
        return new Vector(n,values);
    }
    static Entry item(String id) {
        return new Entry(hash(id),hash(id+" body"),hash(id+" signature"),8,false,8,vector(8,0));
    }
    final Entry first=item(OWNER);
    final Entry second=new Entry(hash("other"),hash("source"),hash("alternate"),9999,true,17,vector(17,1023));
    final Entry missing=new Entry(hash("long"),hash("large"),hash("fallback"),9500,false,9500,null);
    static BehaviorSnapshot snapshot(Entry... entries) {
        return new BehaviorSnapshot(AUTH,POLICY,QUERY,INVENTORY,List.of(entries));
    }
    byte[] original() {return snapshot(first,second,missing).encode();}
    void bad(byte[] data) {
        var failure=assertThrows(LocalEmbeddings.Failure.class,()->BehaviorSnapshot.decode(data));
        assertThat(failure.getMessage()).isEqualTo("invalid_cache");
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getSuppressed()).isEmpty();
    }
    byte[] resign(byte[] data) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        digest.update(data,36,data.length-36);
        System.arraycopy(digest.digest(),0,data,4,32);
        return data;
    }
    @Test void exactMixedRoundTrip() {
        byte[] data=original();
        var value=BehaviorSnapshot.decode(data);
        assertThat(value.authority()).isEqualTo(AUTH);
        assertThat(value.policy()).isEqualTo(POLICY);
        assertThat(value.query()).isEqualTo(QUERY);
        assertThat(value.inventory()).isEqualTo(INVENTORY);
        assertThat(value.entries()).hasSize(3);
        assertThat(value.entries().getFirst().key()).isEqualTo(hash(OWNER));
        assertThat(value.entries().getFirst().selected()).isEqualTo(first.full());
        assertThat(value.entries().getFirst().tokens()).isEqualTo(8);
        assertThat(value.entries().getFirst().used()).isEqualTo(8);
        assertThat(value.entries().getFirst().switched()).isFalse();
        assertThat(value.entries().getFirst().vector().values()).containsExactly(first.vector().values());
        var compact=value.entries().get(1);
        assertThat(compact.switched()).isTrue();
        assertThat(compact.tokens()).isEqualTo(9999);
        assertThat(compact.used()).isEqualTo(17);
        assertThat(compact.selected()).isEqualTo(second.alternative());
        assertThat(compact.full()).isEqualTo(second.full());
        assertThat(compact.vector().tokens()).isEqualTo(17);
        assertThat(compact.vector().values()).containsExactly(second.vector().values());
        assertThat(value.entries().getLast().vector()).isNull();
        assertThat(value.entries().getLast()).isEqualTo(missing);
        assertThat(value.encode()).isEqualTo(data);
        assertThat(data.length).isEqualTo(ROW+3*(96+9)+2*4096);
        assertThrows(UnsupportedOperationException.class,()->value.entries().clear());
    }
    @Test void noSourceInFileOrDiagnostics() {
        var example=snapshot(first,second);
        String text=new String(example.encode(),UTF_8);
        assertThat(text).doesNotContain(OWNER,"grant-private","profile-private","prefix-private","unpublished","signature");
        assertThat(text).doesNotContain(AUTH,QUERY,INVENTORY);
        assertThat(example.toString()).doesNotContain(AUTH,POLICY,QUERY,INVENTORY);
        assertThat(first.toString()).doesNotContain(hash(OWNER));
    }
    @Test void checksumCoversHeaderAndValues() {
        for(int i:List.of(0,1,3,4,35,36,68,100,132,164,ROW,DATA,DATA+98,original().length-1)) {
            byte[] data=original();
            data[i]^=1;
            bad(data);
        }
    }
    @Test void rejectTruncationAndAppendedDataWithEvenValidDigest() throws Exception {
        var source=original();
        for(int length:List.of(0,1,3,4,10,36,68,100,ROW,DATA,DATA+64,DATA+4095,source.length-1,source.length+1)) {
            byte[] data=Arrays.copyOf(source,length);
            bad(data);
            if(length>=36) bad(resign(data));
        }
    }
    @Test void countsBoundedBeforeAllocation() throws Exception {
        for(int count:List.of(-1,Integer.MIN_VALUE,0,1,2,4,20001,Integer.MAX_VALUE)) {
            byte[] data=original();
            ByteBuffer.wrap(data).putInt(ROW-4,count);
            bad(resign(data));
        }
    }
    @Test void decoderRejectsImpossibleTokenCounts() throws Exception {
        for(int invalid:List.of(0,-1,Integer.MAX_VALUE,1048577)) {
            var data=original();
            ByteBuffer.wrap(data).putInt(ROW+96,invalid);
            bad(resign(data));
            data=original();
            ByteBuffer.wrap(data).putInt(DATA-4,invalid);
            bad(resign(data));
        }
        var inconsistent=original();
        ByteBuffer.wrap(inconsistent).putInt(DATA-4,7);
        bad(resign(inconsistent));
        var flag=original();
        flag[ROW+100]=2;
        bad(resign(flag));
    }
    @Test void duplicatesAndEmptyPublicationRejected() throws Exception {
        var duplicate=original();
        System.arraycopy(duplicate,ROW,duplicate,DATA+4096,32);
        bad(resign(duplicate));
        assertThrows(LocalEmbeddings.Failure.class,()->snapshot(first,first).encode());
        assertThrows(LocalEmbeddings.Failure.class,()->snapshot(missing).encode());
        assertThrows(LocalEmbeddings.Failure.class,()->snapshot().encode());
        var none=Arrays.copyOf(original(),DATA);
        ByteBuffer.wrap(none).putInt(ROW-4,1).putInt(ROW+96,9000).putInt(DATA-4,9000);
        bad(resign(none));
    }
    @Test void authenticatedNonFiniteAndUnnormalizedFloatsRejected() throws Exception {
        for(float invalid:new float[]{Float.NaN,Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY,0f,.99f,1.01f,Float.MAX_VALUE}) {
            var data=original();
            ByteBuffer.wrap(data).putFloat(DATA,invalid);
            bad(resign(data));
        }
        var two=original();
        ByteBuffer.wrap(two).putFloat(DATA+4,1);
        bad(resign(two));
    }
    @Test void defensiveCopySurvivesBufferMutation() {
        byte[] bytes=original();
        var value=BehaviorSnapshot.decode(bytes);
        Arrays.fill(bytes,(byte)0);
        Arrays.fill(value.entries().getFirst().vector().values(),0);
        assertThat(value.encode()).isEqualTo(original());
    }
    @Test void writerRejectsInconsistentEntries() {
        for(var bad:List.of(
                new Entry(hash("f"),AUTH,QUERY,8,false,8,null),
                new Entry(hash("f"),AUTH,QUERY,8,true,2,vector(8,0)),
                new Entry(hash("f"),AUTH,QUERY,8,false,8,new Vector(8,new float[1024])),
                new Entry(hash("f"),AUTH,QUERY,8,false,8,new Vector(8,new float[]{1})),
                new Entry(hash("f"),AUTH,QUERY,8,false,7,vector(7,0)),
                new Entry(hash("f"),AUTH,QUERY,0,true,1,vector(1,0)),
                new Entry(hash("f"),AUTH,QUERY,9000,false,9000,vector(9000,0)))) {
            assertThrows(LocalEmbeddings.Failure.class,()->snapshot(first,bad).encode());
        }
    }
}
