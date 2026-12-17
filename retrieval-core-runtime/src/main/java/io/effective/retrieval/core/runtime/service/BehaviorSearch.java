package io.effective.retrieval.core.runtime.service;

import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.Document;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.output.ResponseJson;

/** Shared Java behavior ranking and bounded presentation. A lead never verifies a claim. */
public final class BehaviorSearch {
    interface Query {Vector encode(String text,Runnable check);}
    private final Query query;
    private final BehaviorIndex index;
    private final AgentReferences refs;

    public BehaviorSearch(BehaviorIndex index,AgentReferences refs) {
        this(index,refs,(text,check)->LocalEmbeddings.infer(List.of(),List.of(text),check).getFirst());
    }
    BehaviorSearch(BehaviorIndex index,AgentReferences refs,Query query) {
        this.index=index;
        this.refs=refs;
        this.query=query;
    }
    public Map<String,Object> search(Map<String,Object> args) {
        try {
            Request request=Request.parse(args);
            var project=index.project();
            if (!project.valid()) return AgentLookup.error("project_unavailable","Restart with a valid project root.");
            if (!AgentCapabilities.probe(project.root()).strict())
                return AgentLookup.error("platform_unavailable","Check platform prerequisites.");
            if(refs==null) return index.read(page->answer(page,request,null));
            return refs.semantic(index,(page,pending)->answer(page,request,pending));
        } catch(Failure failure) {
            return failureResponse(failure);
        } catch(Exception invalid) {
            return AgentLookup.error("unavailable","Use literal lookup.");
        }
    }
    static Map<String,Object> failureResponse(Failure failure) {
        return AgentLookup.error(failure.getMessage(),"Check the query and index status or use literal lookup.");
    }
    private Map<String,Object> answer(BehaviorIndex.Page page,Request request,AgentReferences.Pending pending) {
        var question=query.encode(request.query,page.check());
        return render(page,request,question,pending);
    }
    record Request(String query,int limit,int maxBytes,Double cutoff,String family,String cursor) {
        private static final Set<String> KEYS=Set.of("query","limit","maxBytes","cutoff","family","semanticCursor");
        private static void valid(boolean ok) {if(!ok) throw new Failure("invalid_request");}
        private static String handle(Object value) {
            valid(value==null || value instanceof String s && s.matches("[a-f0-9]{32}"));
            return (String)value;
        }
        static Request parse(Map<String,Object> args) {
            valid(args.values().stream().noneMatch(Objects::isNull) && KEYS.containsAll(args.keySet()));
            valid(args.get("query") instanceof String);
            String query=(String)args.get("query");
            valid(!query.isBlank() && query.equals(query.strip()) && query.length()<=2048
                    && query.codePointCount(0,query.length())<=1024 && UTF_8.newEncoder().canEncode(query)
                    && query.codePoints().noneMatch(c->Character.isISOControl(c) || Character.getType(c)==Character.FORMAT
                    || c==0x2028 || c==0x2029));
            Object limit=args.getOrDefault("limit",5),size=args.getOrDefault("maxBytes",4096),cut=args.get("cutoff");
            valid(limit instanceof Integer n && n>=1 && n<=5);
            valid(size instanceof Integer n && n>=1024 && n<=32768);
            valid(cut==null || cut instanceof Number n && Math.abs(n.doubleValue())<=1);
            return new Request(query,(int)limit,(int)size,cut==null?null:((Number)cut).doubleValue(),
                    handle(args.get("family")),handle(args.get("semanticCursor")));
        }
        @Override public String toString() {return "BehaviorRequest";}
    }
    record Hit(Document doc,double score) {}
    static List<Hit> ranked(BehaviorIndex.Page page,Vector question) {
        var rows=new ArrayList<Hit>();
        var entries=page.snapshot().entries();
        var query=question.values();
        for(int i=0;i<entries.size();i++) {
            var vector=entries.get(i).vector();
            if(vector==null) continue;
            double score=0;
            var document=vector.values();
            for(int j=0;j<query.length;j++) score+=(double)query[j]*document[j];
            rows.add(new Hit(page.input().documents().get(i),score));
        }
        rows.sort(Comparator.comparingDouble(Hit::score).reversed().thenComparing(h->h.doc.id()));
        return rows;
    }
    private static String token(Object... parts) {
        return LocalEmbeddings.hash(ResponseJson.toJsonRaw(parts)).substring(7,39);
    }
    private static String cursor(String key,Request request,int offset) {
        return token("next",key,request.family,offset);
    }
    private static LinkedHashMap<String,Object> row(ReferenceTree tree,Hit hit) {
        var d=hit.doc;
        var line=tree.required(d.path()).split("\n",-1)[d.start()-1];
        var preview=line.substring(0,line.offsetByCodePoints(0,Math.min(112,line.codePointCount(0,line.length()))));
        return new LinkedHashMap<>(Map.of("id",d.id(),"score",hit.score,"path",d.path(),"start",d.start(),"end",d.end(),
                "preview",preview,"clipped",d.end()>d.start() || !line.equals(preview)));
    }
    static Map<String,Object> render(BehaviorIndex.Page page,Request request,Vector question,AgentReferences.Pending pending) {
        var ranked=ranked(page,question);
        var eligible=ranked.stream().filter(h->request.cutoff==null || h.score>=request.cutoff).toList();
        var best=eligible.stream().limit(20).toList();
        String key=token("behavior-v1",request.query,request.cutoff,request.maxBytes,request.limit,page.binding(),
                best.stream().map(h->List.of(h.doc.id(),h.score)).toList());
        var families=new LinkedHashMap<String,List<Hit>>();
        for(var hit:best) {
            String family=hit.doc.id().split("\\(",2)[0];
            families.computeIfAbsent(token("overloads",key,family),k->new ArrayList<>()).add(hit);
        }
        if(request.family!=null) {
            var group=families.get(request.family);
            if(group==null || group.size()<2) throw new Failure("stale");
            families.clear();
            for(var hit:group) families.put(hit.doc.id(),List.of(hit));
        }
        int start=0;
        if(request.cursor!=null) {
            for(int i=1;i<families.size();i++) if(request.cursor.equals(cursor(key,request,i))) start=i;
            if(start==0) throw new Failure("stale");
        }
        var rows=new ArrayList<Map<String,Object>>();
        var out=new LinkedHashMap<String,Object>(page.coverage());
        out.putAll(Map.of("status",families.isEmpty()?"no_candidates":"candidates","mode","semantic","confidence","HEURISTIC",
                "untrusted",true,"order","dot_desc_id_asc","candidateLimit",20,"candidateCapReached",eligible.size()>20,
                "filtered",ranked.size()-eligible.size(),"rows",rows,"next","Verify in source. Missing leads do not prove absence."));
        if(request.cutoff!=null) out.put("cutoffInclusive",request.cutoff);
        out.put("truncated",eligible.size()>20);
        var choices=new ArrayList<>(families.entrySet());
        for(int i=start;i<choices.size() && rows.size()<request.limit;i++) {
            var family=choices.get(i);
            var hit=family.getValue().getFirst();
            var d=hit.doc;
            var row=row(page.tree(),hit);
            row.put("overloads",family.getValue().size());
            if(family.getValue().size()>1) row.put("family",family.getKey());
            if(pending!=null) pending.attach(row,new AgentReferences.Anchor(d.path(),d.start(),"lead",d.id(),d.start()));
            rows.add(row);
            boolean more=i+1<choices.size();
            if(more) out.put("semanticCursor",cursor(key,request,i+1));
            else out.remove("semanticCursor");
            out.put("truncated",more || eligible.size()>20);
            if(AgentLookup.size(out)>request.maxBytes) {
                if(pending!=null) pending.discard(row);
                rows.removeLast();
                if(rows.isEmpty()) throw new Failure("response_limit");
                out.put("semanticCursor",cursor(key,request,i));
                out.put("truncated",true);
                break;
            }
        }
        return out;
    }
}
