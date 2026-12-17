package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.EmbeddingRuntime.Session;
import java.util.List;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;

/** Lazily start one worker only if a selected input must be measured or encoded. */
final class BehaviorEncoder implements BehaviorRefresh.Encoder,AutoCloseable {
    interface Worker extends AutoCloseable {
        Session protocol();
        void alive();
        void close();
    }
    private final java.util.function.Supplier<Worker> start;
    private Worker worker;
    private Session session;
    private boolean closed;
    BehaviorEncoder(java.util.function.Supplier<Worker> start) {this.start=start;}
    BehaviorEncoder(Runnable check) {
        this(()->{
            check.run();
            return EmbeddingRuntime.current().worker(check);
        });
    }
    private Session protocol() {
        if(closed) throw new LocalEmbeddings.Failure("unavailable");
        if(worker==null) {
            worker=start.get();
            try {
                session=worker.protocol();
                session.context();
            } catch(RuntimeException | Error failure) {
                // A lost grant must reach the refresh path even if worker cleanup fails.
                try {close();}
                catch(RuntimeException cleanup) {
                    if(cleanup!=failure) failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
        return session;
    }
    @Override public int count(String text) {
        int count=protocol().count(text);
        worker.alive();
        return count;
    }
    @Override public List<Vector> encode(List<String> docs,List<Integer> sizes) {
        var rows=protocol().documents(docs,sizes);
        worker.alive();
        return rows;
    }
    List<Vector> infer(List<String> docs,List<String> questions) {
        var rows=protocol().encode(docs,questions);
        worker.alive();
        return rows;
    }
    @Override public void close() {
        if(closed) return;
        closed=true;
        if(worker!=null) worker.close();
    }
}
