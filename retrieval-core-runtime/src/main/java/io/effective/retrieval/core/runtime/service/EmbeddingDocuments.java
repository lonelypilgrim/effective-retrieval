package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One owner per kind. Only checked source ranges are handed to domain projections. */
record EmbeddingDocuments(String owner,EmbeddingProjection projection) {
    record Document(String id,String path,int start,int end,String text,String compact) {
        Document(String id,String path,int start,int end,String text) {
            this(id,path,start,end,text,"");
        }
        @Override public String toString() {return "Document";}
    }
    record Inventory(List<Document> documents,List<String> excluded) {
        @Override public String toString() {return "Inventory";}
    }
    static EmbeddingDocuments select(List<RetrievalPlugin> plugins,String kind) {
        EmbeddingDocuments found=null;
        for(var plugin:plugins) {
            var p=plugin.embedding().filter(c->kind.equals(c.kind()));
            if (p.isEmpty()) continue;
            require(found==null && plugin.descriptor().artifactKinds().contains(kind) && !p.get().revision().isBlank());
            found=new EmbeddingDocuments(plugin.descriptor().id(),p.get());
        }
        require(found!=null);
        return found;
    }
    private static void require(boolean valid) {if (!valid) throw new IllegalArgumentException();}
    Inventory checked(ReferenceTree tree,IncomingEvidence.View graph) {
        var claims=graph.claimed(projection.kind());
        var selected=new ArrayList<Artifact>();
        for(var a:graph.artifacts()) if (projection.kind().equals(a.kind())) selected.add(graph.artifact(a.id()));
        return project(tree,selected,claims);
    }
    Inventory project(ReferenceTree tree,List<Artifact> selected,Set<String> claimed) {
        if(selected.size()>20000) throw new LocalEmbeddings.Failure("input_limit");
        require(selected.size()==claimed.size());
        var seen=new HashSet<String>();
        var docs=new TreeMap<String,Document>();
        var excluded=new TreeSet<String>();
        var sources=new HashMap<String,String[]>();
        int remaining=64<<20, alternatives=64<<20;
        for(var a:selected) {
            String id=a.id(),file=a.sourceLocation();
            require(claimed.contains(id) && seen.add(id) && projection.kind().equals(a.kind())
                    && id.equals(a.kind()+":"+a.qualifiedName()) && owner.equals(a.producer()));
            var lines=sources.computeIfAbsent(file,k->tree.required(k).split("\n",-1));
            var first=a.evidence().getFirst();
            for(var e:a.evidence()) {
                require(owner.equals(e.producer()) && file.equals(e.sourcePath()) && e.lineStart()!=null && e.lineEnd()!=null
                        && e.lineStart()>0 && e.lineEnd()>=e.lineStart() && e.lineEnd()<=lines.length);
                if (!e.lineStart().equals(first.lineStart()) || !e.lineEnd().equals(first.lineEnd())) excluded.add(id);
            }
            int start=first.lineStart(),end=first.lineEnd();
            String body=String.join("\n",Arrays.copyOfRange(lines,start-1,end));
            String text=projection.prepare(a,body,tree.generation());
            if (excluded.contains(id)) continue;
            int bytes=text.getBytes(UTF_8).length;
            require(!text.isBlank() && UTF_8.newEncoder().canEncode(text));
            if (bytes>262144 || (remaining-=bytes)<0) throw new LocalEmbeddings.Failure("input_limit");
            String compact=projection.compact(a);
            int length=compact.getBytes(UTF_8).length;
            if(length>262144 || (alternatives-=length)<0 || !UTF_8.newEncoder().canEncode(compact))
                throw new LocalEmbeddings.Failure("input_limit");
            docs.put(id,new Document(id,file,start,end,text,compact));
        }
        return new Inventory(List.copyOf(docs.values()),List.copyOf(excluded));
    }
}
