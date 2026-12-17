package io.effective.retrieval.core.runtime.service;

import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;

/** Explicit operator API only. Never register this as a tool. */
public final class LocalEmbeddings {
    private LocalEmbeddings() {}
    public record Vector(int tokens,float[] values) {
        public Vector {values=values.clone();}
        @Override public float[] values() {return values.clone();}
        @Override public String toString() {return "Vector";}
    }
    public static final class Failure extends RuntimeException {
        Failure(String code) {
            super(code,null,false,false);
        }
    }

    public record Encoded(String id,String path,int start,int end,String digest,Vector vector) {
        @Override public String toString() {return "Encoded";}
    }
    public record Result(String generation,String documentSpace,String querySpace,
                         List<Encoded> documents,List<String> excluded,List<Vector> queries) {
        public Result {
            documents=List.copyOf(documents);
            excluded=List.copyOf(excluded);
            queries=List.copyOf(queries);
        }
        @Override public String toString() {return "Result";}
    }
    static String hash(String text) {
        return io.effective.retrieval.core.runtime.index.FileFactCache.contentHash(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static final String SPACE="qwen:last:1024:unit-f32-v1:"+QwenWorker.ASSETS;
    static String querySpace() {return hash(SPACE+"\0query\0"+QwenProtocol.PREFIX);}
    static String documentSpace(EmbeddingDocuments provider) {
        var p=provider.projection();
        return hash(SPACE+"\0document\0"+io.effective.retrieval.core.runtime.output.ResponseJson.toJsonRaw(
                List.of(provider.owner(),p.kind(),p.revision())));
    }
    interface Read<T> {T apply(ReferenceTree tree,EncoderGrant authority,Runnable check) throws Exception;}
    static <T> T checked(AgentProject project,Path file,String kind,long millis,BooleanSupplier cancel,Read<T> read) {
        try(var authority=EncoderGrant.open(project.root(),file,kind,"indexed-java",cancel,millis)) {
            return watched(project,authority,read);
        } catch(Failure f) {throw new Failure(f.getMessage());}
        catch(Exception | LinkageError e) {throw new Failure("unavailable");}
    }
    static <T> T watched(AgentProject project,EncoderGrant authority,Read<T> read) {
        var completed=new boolean[1];
        try {
            T value=ReferenceTree.watched(project,null,true,(tree,guard)->{
                Runnable check=()->{
                    authority.check();
                    try {
                        LinuxSourceGuard.require(project.valid());
                        guard.unchanged();
                    } catch(Exception e) {throw new Failure("revoked");}
                };
                check.run();
                T result=read.apply(tree,authority,check);
                check.run();
                completed[0]=true;
                return result;
            });
            authority.check();
            return value;
        } catch(Failure f) {throw new Failure(f.getMessage());}
        catch(Exception | LinkageError e) {throw new Failure(completed[0]?"revoked":"unavailable");}
    }
    static List<Vector> infer(List<String> documents,List<String> queries,Runnable check) {
        try(var worker=QwenWorker.start(Path.of(System.getProperty("user.home")),Path.of("/tmp"),check)) {
            var protocol=worker.protocol();
            protocol.context();
            var vectors=protocol.encode(documents,queries);
            worker.alive();
            return vectors;
        }
    }
    static Result result(String generation,EmbeddingDocuments provider,EmbeddingDocuments.Inventory inventory,List<Vector> vectors) {
        var documents=new ArrayList<Encoded>();
        for(var doc:inventory.documents()) {
            documents.add(new Encoded(doc.id(),doc.path(),doc.start(),doc.end(),hash(doc.text()),vectors.get(documents.size())));
        }
        return new Result(generation,documentSpace(provider),querySpace(),documents,inventory.excluded(),
                vectors.subList(documents.size(),vectors.size()));
    }
    static EmbeddingDocuments.Inventory inventory(AgentProject project,ReferenceTree tree,EmbeddingDocuments provider) {
        var graph=new IncomingEvidence().typed(project.root(),new CachingGraphSnapshotStore(),tree.generation(),true);
        return provider.checked(tree,graph);
    }
    public static Result encode(AgentProject project,RetrievalRuntimeFactory factory,Path grant,String kind,
                                List<String> queries,long millis,BooleanSupplier cancel) {
        return checked(project,grant,kind,millis,cancel,(tree,authority,check)->{
            QwenProtocol.limit(queries!=null && queries.size()<=128);
            List<String> questions;
            try {questions=List.copyOf(queries);}
            catch(NullPointerException invalid) {throw new Failure("input_limit");}
            var provider=factory.embeddings(kind);
            var inventory=inventory(project,tree,provider);
            if(inventory.documents().isEmpty()) throw new Failure("unavailable");
            var inputs=inventory.documents().stream().map(EmbeddingDocuments.Document::text).toList();
            var vectors=infer(inputs,questions,check);
            return result(tree.generation(),provider,inventory,vectors);
        });
    }
}
