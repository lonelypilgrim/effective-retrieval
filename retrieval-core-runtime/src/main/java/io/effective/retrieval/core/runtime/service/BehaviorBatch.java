package io.effective.retrieval.core.runtime.service;

import java.util.*;
import java.util.function.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

/** Only successful index publications feed this clock. Never queue per-file jobs. */
final class BehaviorBatch {
    private String committed,pending;
    private int changes;
    private long first,last;

    boolean due(long now,String generation) {
        if(generation==null) return false;
        if(generation.equals(committed)) {
            committed(generation);
            return false;
        }
        if(!generation.equals(pending)) {
            if(changes++==0) first=now;
            last=now;
            pending=generation;
        }
        return changes>=8 || now-last>=2000 || now-first>=15000;
    }
    void committed(String generation) {
        committed=generation;
        pending=null;
        changes=0;
    }
    static void watch(LongSupplier clock,BooleanSupplier stop,Supplier<String> generation,
                      Supplier<Map<String,Object>> refresh,Consumer<Map<String,Object>> report,Runnable wait) {
        var batch=new BehaviorBatch();
        long retry=clock.getAsLong();
        while(!stop.getAsBoolean()) {
            long now=clock.getAsLong();
            String observed=generation.get();
            if(batch.due(now,observed) && now>=retry) {
                try {
                    var result=refresh.get();
                    report.accept(result);
                    // A newer receipt during refresh must be observed again, even after a no-op index.
                    batch.committed(observed);
                } catch(Failure error) {
                    if(!Set.of("busy","unavailable","revoked").contains(error.getMessage())) throw error;
                    report.accept(Map.of("error",error.getMessage()));
                    retry=clock.getAsLong()+1000;
                }
            }
            wait.run();
        }
    }
}
