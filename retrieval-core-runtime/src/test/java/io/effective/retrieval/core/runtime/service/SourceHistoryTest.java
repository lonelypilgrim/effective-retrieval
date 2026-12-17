package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class SourceHistoryTest {
    private final SourceHistory history=new SourceHistory();
    private final byte[] input={65,66,67};
    private LinuxSourceGuard.Stamp stamp(int n) {
        return new LinuxSourceGuard.Stamp(1,2,input.length,3,"time"+n);
    }
    private StreamedSource.Observation read(SourceHistory.Batch batch,String key,int n) throws Exception {
        var in=new ByteArrayInputStream(input);
        var result=batch.read(key,stamp(n),in,new StreamedSource());
        assertThat(in.available()).isZero();
        assertThat(result.safe()).isTrue();
        assertThat(result.unsupported()).isFalse();
        return result;
    }
    private void pair(Map<String,Integer> files,int dirty,int decoded) throws Exception {
        try(var batch=history.begin()) {
            var seen=new HashMap<String,StreamedSource.Observation>();
            for(var e:files.entrySet()) seen.put(e.getKey(),read(batch,e.getKey(),e.getValue()));
            batch.nextPass();
            for(var e:files.entrySet()) {
                var value=read(batch,e.getKey(),e.getValue());
                assertThat(value).isEqualTo(seen.get(e.getKey()));
            }
            batch.commit();
        }
        assertThat(history.dirty()).isEqualTo(dirty);
        assertThat(history.decodes()).isEqualTo(decoded);
        assertThat(history.size()).isEqualTo(files.size());
    }

    @Test void firstPassDeltaCoalescesAndCountsDeletionAndRename() throws Exception {
        var initial=Map.of("a",1,"b",1,"c",1);
        pair(initial,3,3);
        pair(initial,0,0);
        pair(Map.of("a",9,"b",1,"c",1),1,1);
        pair(Map.of("a",9,"b",1,"d",1),2,1);
        pair(Map.of("a",9),2,0);
        pair(Map.of(),1,0);
        pair(Map.of(),0,0);
        pair(initial,3,3);
        history.clear();
        assertThat(history.size()).isZero();
        pair(initial,3,3);
    }

    @Test void everyStampComponentCanForceDecode() throws Exception {
        var start=stamp(0);
        for(var changed:List.of(new LinuxSourceGuard.Stamp(9,2,3,3,"time0"),
                new LinuxSourceGuard.Stamp(1,9,3,3,"time0"),
                new LinuxSourceGuard.Stamp(1,2,3,4,"time0"),stamp(2))) {
            history.clear();
            pair(Map.of("a",0),1,1);
            assertThat(changed).isNotEqualTo(start);
            try(var batch=history.begin()) {
                var value=batch.read("a",changed,new ByteArrayInputStream(input),new StreamedSource());
                assertThat(value.safe()).isTrue();
                batch.nextPass();
                batch.commit();
            }
            assertThat(history.decodes()).isOne();
            assertThat(history.dirty()).isOne();
        }
    }

    @Test void digestMismatchOrShortReadDiscardsBothPassesAndForcesColdRetry() throws Exception {
        var files=Map.of("a",1);
        for(var fault:List.of(new byte[]{65,66,68},new byte[]{65,66},new byte[]{0,66,67})) {
            for(boolean second:List.of(false,true)) {
                history.clear();
                pair(files,1,1);
                try(var batch=history.begin()) {
                    if(second) {
                        read(batch,"a",1);
                        batch.nextPass();
                    }
                    var source=new ByteArrayInputStream(fault);
                    assertThatThrownBy(()->batch.read("a",stamp(1),source,new StreamedSource()))
                            .isInstanceOf(IOException.class);
                    assertThat(source.available()).isZero();
                }
                assertThat(history.size()).isZero();
                pair(files,1,1);
                pair(files,0,0);
            }
        }
    }

    @Test void closeRacesCannotRepublishDiscardedState() throws Exception {
        pair(Map.of("a",1),1,1);
        try(var earlier=history.begin()) {
            read(earlier,"a",1);
            earlier.nextPass();
            read(earlier,"a",1);
            var other=Thread.startVirtualThread(()->{
                try(var failed=history.begin()) {
                    assertThat(failed).isNotNull();
                }
            });
            other.join();
            assertThat(history.size()).isZero();
            earlier.commit();
        }
        assertThat(history.size()).isZero();
        pair(Map.of("a",1),1,1);
        try(var older=history.begin()) {
            read(older,"a",1);
            pair(Map.of("b",1,"c",2),3,2);
            older.nextPass();
            older.commit();
        }
        assertThat(history.size()).isEqualTo(2);
        pair(Map.of("b",1,"c",2),0,0);
    }

    @Test void unsafeTextAndUnsupportedWindowDecisionsAreContentBound() throws Exception {
        for(var raw:List.of(new byte[]{-1,2,3},new byte[]{13,65,65},new byte[]{0,65,66})) {
            history.clear();
            var exact=new StreamedSource().read(new ByteArrayInputStream(raw),3);
            assertThat(!exact.safe() || exact.unsupported()).isTrue();
            for(int i=0;i<2;i++) {
                try(var batch=history.begin()) {
                    assertThat(batch.read("f",stamp(0),new ByteArrayInputStream(raw),new StreamedSource()))
                            .isEqualTo(exact);
                    batch.nextPass();
                    assertThat(batch.read("f",stamp(0),new ByteArrayInputStream(raw),new StreamedSource()))
                            .isEqualTo(exact);
                    batch.commit();
                }
                assertThat(history.decodes()).isEqualTo(1-i);
            }
        }
    }

    @Test void boundedNamesAndEntryCountBypassRetention() throws Exception {
        var names=new LinkedHashMap<String,Integer>();
        for(int i=0;i<4096;i++) names.put("p"+i,1);
        for(var limit:List.of(names,Map.of("f".repeat(262144),1))) {
            history.clear();
            pair(limit,limit.size(),limit.size());
            pair(limit,0,0);
            try(var batch=history.begin()) {
                var stream=new StreamedSource();
                for(String key:limit.keySet()) {
                    batch.read(key,stamp(1),new ByteArrayInputStream(input),stream);
                }
                read(batch,"x",1);
                read(batch,"y",1);
                batch.nextPass();
                read(batch,limit.keySet().iterator().next(),1);
                batch.commit();
            }
            assertThat(history.size()).isZero();
            assertThat(history.decodes()).isEqualTo(3);
            assertThat(history.dirty()).isEqualTo(-1);
            pair(limit,limit.size(),limit.size());
        }
    }
}
