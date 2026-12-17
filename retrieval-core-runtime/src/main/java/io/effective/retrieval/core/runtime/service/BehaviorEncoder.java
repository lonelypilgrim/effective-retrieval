package io.effective.retrieval.core.runtime.service;

import java.nio.file.Path;
import java.util.List;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;

/** Lazily start one worker only if a selected input must be measured or encoded. */
final class BehaviorEncoder implements BehaviorRefresh.Encoder,AutoCloseable {
    interface Worker extends AutoCloseable {
        QwenProtocol protocol();
        void alive();
        void close();
    }
    private final java.util.function.Supplier<Worker> start;
    private Worker worker;
    BehaviorEncoder(java.util.function.Supplier<Worker> start) {this.start=start;}
    BehaviorEncoder(Runnable check) {
        this(()->QwenWorker.start(Path.of(System.getProperty("user.home")),Path.of("/tmp"),check));
    }
    private QwenProtocol protocol() {
        if(worker==null) {
            worker=start.get();
            worker.protocol().context();
        }
        return worker.protocol();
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
    @Override public void close() {if(worker!=null) worker.close();}
}
