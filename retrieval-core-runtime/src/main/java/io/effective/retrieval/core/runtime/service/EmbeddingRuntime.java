package io.effective.retrieval.core.runtime.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;

/** Closed composition. Never load execution, authorization or storage code from a project. */
sealed interface EmbeddingRuntime {
    interface Authority extends AutoCloseable {
        boolean partial();
        String identity();
        void check();
        void close();
    }

    /** Worker-owned transport. No callers receive a socket, process or model path. */
    interface Session {
        void context();
        int count(String text);
        List<Vector> documents(List<String> docs,List<Integer> sizes);
        List<Vector> encode(List<String> docs,List<String> queries);
    }

    /** Available only inside one exclusive locked callback. */
    interface Lease {
        BehaviorSnapshot load() throws IOException;
        String binding();
        void publish(BehaviorSnapshot snapshot,Runnable check) throws IOException;
        void finishRead();
        void purge() throws IOException;
    }
    interface Use<T> {T apply(Lease lease) throws Exception;}

    Authority authorize(Path root,Path file,String kind,BooleanSupplier cancel,long millis);
    Authority cache(Path root,Path home,BooleanSupplier cancel);
    BehaviorEncoder.Worker worker(Runnable check);
    void initialize(Path root,Path home);
    <T> T locked(Path root,Path home,Use<T> use);

    static EmbeddingRuntime current() {return select(true);}
    static EmbeddingRuntime select(boolean enabled) {
        if (!enabled || !LinuxSourceGuard.supported()) throw new Failure("platform_unavailable");
        return Linux.INSTANCE;
    }

    // Constants only. Retain existing spaces without loading or inspecting installed files.
    static String space() {return "qwen:last:1024:unit-f32-v1:"+QwenWorker.ASSETS;}
    static String prefix() {return QwenProtocol.PREFIX;}

    enum Linux implements EmbeddingRuntime {
        INSTANCE;
        public Authority authorize(Path root,Path file,String kind,BooleanSupplier cancel,long millis) {
            return EncoderGrant.open(root,file,kind,"indexed-java",cancel,millis);
        }
        public Authority cache(Path root,Path home,BooleanSupplier cancel) {
            return EncoderGrant.cache(root,home.resolve("policy/grant.json"),cancel,7200000);
        }
        public BehaviorEncoder.Worker worker(Runnable check) {
            return QwenWorker.start(Path.of(System.getProperty("user.home")),Path.of("/tmp"),check);
        }
        public void initialize(Path root,Path home) {BehaviorStore.initialize(root,home);}
        public <T> T locked(Path root,Path home,Use<T> use) {
            return BehaviorStore.locked(root,home,use::apply);
        }
    }
}
