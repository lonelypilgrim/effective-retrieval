package io.effective.retrieval.core.runtime.service;

import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Detached while in use under the references lock. Only successful observations are reattached. */
final class VerifiedEvidence {
    static final class Work {
        public int decodes,inventoryHits,declarations,methodHits,invocations,edgeHits,before,after;
        public long inventoryHitNs,methodHitNs,edgeHitNs;
        public long decodeNs,declarationNs,invocationNs,beforeNs,afterNs;
    }
    private record Binding(Path root,String project,String generation,FileVerification.Publication publication) {}
    // Within one pinned snapshot, incoming calls have one merged link per source/target
    // triple (type is always calls). Its ordered evidence is fixed by the graph digest.
    private record Edge(String caller,String target,String proof) {}
    private static final Pattern HASH=Pattern.compile("sha256:[0-9a-f]{64}");
    private final Map<String,Integer> lines=new HashMap<>();
    private final Map<Edge,List<Token>> calls=new HashMap<>();
    private int tokens;
    private Binding binding;
    private Map<String,String> inventory;
    final Object owner;
    boolean eligible=true;
    Work work=new Work();

    VerifiedEvidence(Object owner) { this.owner=owner; }

    Map<String,String> inventory(AgentProject project,String generation,FileVerification.Publication publication,
                                 Path cache) throws Exception {
        long lookup=System.nanoTime();
        var current=new Binding(project.root(),project.identity(),generation,publication);
        if (inventory!=null && current.equals(binding)) {
            work.inventoryHits++;
            work.inventoryHitNs+=System.nanoTime()-lookup;
            return inventory;
        }
        lines.clear();
        calls.clear();
        tokens=0;
        binding=current;
        inventory=null;
        var hashes=new HashMap<String,String>();
        work.decodes++;
        long start=System.nanoTime();
        try {
            IncomingEvidence.verifiedFacts(cache,generation,hashes::put,publication.facts());
        } finally { work.decodeNs+=System.nanoTime()-start; }
        eligible=fits(hashes);
        if (!eligible) return hashes;
        inventory=Collections.unmodifiableMap(hashes);
        return inventory;
    }

    void require(IncomingEvidence.View view) {
        view.require(binding.root,binding.generation,binding.publication);
    }

    static boolean fits(Map<String,String> hashes) {
        if (hashes.size()>50_000) return false;
        int remaining=8<<20;
        for(var item:hashes.entrySet()) {
            var path=item.getKey();
            if (path.length()>1024 || item.getValue()==null || !HASH.matcher(item.getValue()).matches()) return false;
            int bytes=path.getBytes(UTF_8).length;
            if (bytes>1024 || (remaining-=bytes)<0) return false;
        }
        return true;
    }

    private boolean reserve(int count,String... ids) {
        if (lines.size()+calls.size()>=4096 || count>16384-tokens) eligible=false;
        for(String id:ids) if (id.length()>1024 || id.getBytes(UTF_8).length>1024) eligible=false;
        if (eligible) tokens+=count;
        return eligible;
    }

    InvocationProvider wrap(InvocationProvider delegate) {
        return new InvocationProvider() {
            @Override public List<Observation> recover(Map<Artifact,String> callers,Map<Artifact,String> targets,
                                                       java.util.function.Predicate<String> indexed) {
                return delegate.recover(callers,targets,indexed);
            }
            @Override public TestRole testRole(Artifact caller,String source,Artifact target,Token token,boolean checked) {
                return delegate.testRole(caller,source,target,token,checked);
            }
            @Override public Set<String> annotationNames(Artifact method,String source) {
                return delegate.annotationNames(method,source);
            }
            public int methodLine(Artifact method,String source) {
                long lookup=System.nanoTime();
                var hit=lines.get(method.id());
                if (hit!=null) {
                    work.methodHits++;
                    work.methodHitNs+=System.nanoTime()-lookup;
                    return hit;
                }
                work.declarations++;
                long start=System.nanoTime();
                int line;
                try { line=delegate.methodLine(method,source); }
                finally { work.declarationNs+=System.nanoTime()-start; }
                if (line>0 && reserve(0,method.id())) lines.put(method.id(),line);
                return line;
            }

            public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
                long lookup=System.nanoTime();
                var key=new Edge(caller.id(),target.id(),edge.id());
                var hit=calls.get(key);
                if (hit!=null) {
                    work.edgeHits++;
                    work.edgeHitNs+=System.nanoTime()-lookup;
                    return hit;
                }
                work.invocations++;
                long start=System.nanoTime();
                List<Token> result;
                try { result=delegate.invocations(caller,source,target,edge); }
                finally { work.invocationNs+=System.nanoTime()-start; }
                if (!result.isEmpty() && reserve(result.size(),key.caller,key.target,key.proof))
                    calls.put(key,List.copyOf(result));
                return result;
            }
        };
    }
}
