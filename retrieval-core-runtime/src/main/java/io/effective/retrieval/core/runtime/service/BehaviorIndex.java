package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.Inventory;
import java.nio.file.Path;
import java.util.*;
import java.util.function.*;

/** The agent can read and revalidate a published snapshot. Only maintenance invokes refresh. */
public final class BehaviorIndex {
    private final AgentProject project;
    AgentProject project() { return project; }
    private final Path home;
    private final boolean partial;
    private final int threshold;
    private final EmbeddingDocuments provider;
    private final Function<ReferenceTree,Inventory> inputs;
    private final Function<Runnable,BehaviorRefresh.Encoder> encoders;
    public static BehaviorIndex configured(AgentProject project,RetrievalRuntimeFactory factory,Path home,
                                            boolean partial,int threshold) {
        var provider=factory.embeddings("java.method");
        return new BehaviorIndex(project,home,partial,threshold,provider,
                tree->LocalEmbeddings.inventory(project,tree,provider),BehaviorEncoder::new);
    }
    BehaviorIndex(AgentProject project,Path home,boolean partial,int threshold,EmbeddingDocuments provider,
                  Function<ReferenceTree,Inventory> inputs,Function<Runnable,BehaviorRefresh.Encoder> encoders) {
        this.project=project;
        this.home=home;
        this.partial=partial;
        this.threshold=threshold;
        this.provider=provider;
        this.inputs=inputs;
        this.encoders=encoders;
    }
    record Page(ReferenceTree tree,Inventory input,BehaviorSnapshot snapshot,String binding,Runnable check) {
        Map<String,Object> coverage() {
            var change=new BehaviorRefresh.Change(snapshot,0,0,0);
            int total=input.documents().size(),omitted=change.omitted();
            return Map.of("eligible",total,"indexed",total-omitted,"omitted",omitted,"switched",change.switched(),
                    "excluded",input.excluded().size(),"complete",omitted==0 && input.excluded().isEmpty());
        }
        @Override public String toString() {return "BehaviorPage";}
    }
    interface Read<T> {T apply(Page page) throws Exception;}
    public Map<String,Object> status() {return read(Page::coverage);}
    <T> T read(Read<T> reader) {
        return access(false,()->false,(store,tree,plan,old,check)->{
            plan.validate(old);
            return reader.apply(new Page(tree,plan.input(),old,store.binding(),check));
        });
    }
    Map<String,Object> refresh(BooleanSupplier cancel) {
        return access(true,cancel,(store,tree,plan,old,check)->{
            BehaviorRefresh.Change change;
            var encoder=encoders.apply(check);
            try(var resource=encoder instanceof AutoCloseable closeable?closeable:null) {
                change=plan.build(old,encoder,check);
            }
            var result=change.snapshot();
            if(old==null || !old.inventory().equals(result.inventory()) || !old.policy().equals(result.policy())
                    || !old.query().equals(result.query())) store.publish(result,check);
            var response=new TreeMap<>(new Page(tree,plan.input(),result,store.binding(),check).coverage());
            response.put("encoded",change.encoded());
            response.put("measured",change.measured());
            response.put("reused",change.reused());
            response.put("generation",tree.generation());
            return response;
        });
    }
    private interface Action<T> {
        T apply(EmbeddingRuntime.Lease store,ReferenceTree tree,BehaviorRefresh plan,BehaviorSnapshot old,Runnable check) throws Exception;
    }
    private <T> T access(boolean write,BooleanSupplier cancel,Action<T> action) {
        var root=project.root();
        var runtime=EmbeddingRuntime.current();
        return runtime.locked(root,home,store->{
            try(var auth=runtime.cache(root,home,cancel)) {
                if(auth.partial()!=partial) throw new Failure("policy_mismatch");
                BehaviorSnapshot snapshot=store.load();
                if(write && snapshot!=null && !auth.identity().equals(snapshot.authority())) {
                    store.purge();
                    snapshot=null;
                }
                final var prior=snapshot;
                try {
                    return LocalEmbeddings.watched(project,auth,(tree,grant,check)->{
                        var plan=new BehaviorRefresh(grant.identity(),LocalEmbeddings.documentSpace(provider),
                                LocalEmbeddings.querySpace(),tree.pin(),threshold,partial,inputs.apply(tree));
                        check.run();
                        T result=action.apply(store,tree,plan,prior,check);
                        store.finishRead();
                        return result;
                    });
                } catch(Failure failure) {
                    if(write && failure.getMessage().equals("revoked")) {
                        // The old watch also observes root directory events. Only independent
                        // confirmation of a lost or replaced grant justifies purging prior rows.
                        boolean withdrawn;
                        try(var current=runtime.cache(root,home,()->false)) {
                            withdrawn=!auth.identity().equals(current.identity());
                        } catch(Failure invalid) {
                            withdrawn="denied".equals(invalid.getMessage());
                        }
                        if(withdrawn) store.purge();
                    }
                    throw failure;
                }
            } catch(Failure f) {
                if(write && f.getMessage().equals("denied")) store.purge();
                throw f;
            }
        });
    }
}
