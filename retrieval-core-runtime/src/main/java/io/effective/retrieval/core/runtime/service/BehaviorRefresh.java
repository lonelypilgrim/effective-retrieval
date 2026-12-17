package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.BehaviorSnapshot.Entry;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.*;
import static io.effective.retrieval.core.runtime.service.LocalEmbeddings.hash;

/** Plan everything first. A clean refresh never touches the tokenizer. */
record BehaviorRefresh(String authority,String model,String query,String pin,int threshold,boolean partial,Inventory input) {
    interface Encoder {
        int count(String text);
        List<Vector> encode(List<String> documents,List<Integer> counts);
    }
    record Change(BehaviorSnapshot snapshot,int measured,int encoded,int reused) {
        int switched() {return (int)snapshot.entries().stream().filter(Entry::switched).count();}
        int omitted() {return (int)snapshot.entries().stream().filter(e->e.vector()==null).count();}
    }
    private String policy() {return hash("qualified-v1:"+model+":"+threshold+":"+partial);}
    private String inventory() {
        var rows=input.documents().stream().map(d->List.of(d.id(),d.path(),d.start(),d.end(),hash(d.text()),hash(d.compact()))).toList();
        return hash(ResponseJson.toJsonRaw(List.of(pin,rows,input.excluded())));
    }
    private boolean compatible(BehaviorSnapshot s) {
        return s!=null && authority.equals(s.authority()) && policy().equals(s.policy()) && query.equals(s.query());
    }
    private static boolean matches(Entry e,Document d) {
        return e!=null && hash(d.id()).equals(e.key()) && hash(d.text()).equals(e.full())
                && hash(d.compact()).equals(e.alternative());
    }
    void validate(BehaviorSnapshot s) {
        if(!compatible(s) || !inventory().equals(s.inventory()) || input.documents().size()!=s.entries().size())
            throw new Failure("stale");
        for(int i=0;i<s.entries().size();i++) {
            var e=s.entries().get(i);
            if(!matches(e,input.documents().get(i)) || e.switched()!=(threshold>0 && e.tokens()>threshold)
                    || !partial && e.vector()==null) throw new Failure("stale");
        }
    }
    Change build(BehaviorSnapshot prior,Encoder encoder,Runnable check) {
        var known=new HashMap<String,Entry>();
        if(compatible(prior)) for(var row:prior.entries()) known.put(row.key(),row);
        var rows=new ArrayList<Entry>();
        var texts=new ArrayList<String>();
        var sizes=new ArrayList<Integer>();
        var positions=new ArrayList<Integer>();
        int measured=0,reused=0;
        for(var doc:input.documents()) {
            check.run();
            String key=hash(doc.id());
            Entry old=known.get(key);
            if(matches(old,doc)) {
                rows.add(old);
                if(old.vector()!=null) reused++;
                continue;
            }
            int full=encoder.count(doc.text());
            measured++;
            boolean compact=threshold>0 && full>threshold;
            String text=compact?doc.compact():doc.text();
            if(text.isBlank()) throw new Failure("unavailable");
            int used=full;
            if(compact) {
                used=encoder.count(text);
                measured++;
            }
            Vector vector=null;
            if(used>8192) {
                if(!partial) throw new Failure("input_limit");
            } else if(old!=null && old.vector()!=null && old.used()==used && old.selected().equals(hash(text))) {
                vector=old.vector();
                reused++;
            } else {
                texts.add(text);
                sizes.add(used);
                positions.add(rows.size());
            }
            rows.add(new Entry(key,hash(doc.text()),hash(doc.compact()),full,compact,used,vector));
        }
        if(texts.isEmpty() && reused==0) throw new Failure("no_eligible_documents");
        check.run();
        if(!texts.isEmpty()) {
            var vectors=encoder.encode(texts,sizes);
            if(vectors.size()!=texts.size()) throw new Failure("invalid_response");
            for(int i=0;i<positions.size();i++) {
                int pos=positions.get(i);
                Entry e=rows.get(pos);
                rows.set(pos,new Entry(e.key(),e.full(),e.alternative(),e.tokens(),e.switched(),e.used(),vectors.get(i)));
            }
        }
        check.run();
        var result=new BehaviorSnapshot(authority,policy(),query,inventory(),rows);
        validate(result);
        return new Change(result,measured,texts.size(),reused);
    }
}
