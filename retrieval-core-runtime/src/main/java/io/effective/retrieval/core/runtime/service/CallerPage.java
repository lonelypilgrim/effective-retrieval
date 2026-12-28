package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentCallers.*;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;
import static java.nio.charset.StandardCharsets.UTF_8;

record CallerPage(Map<String,Object> args,ReferenceTree tree,AgentReferences.Pending pending,int budget) {
    String cursor(int n) {
        var filters=new TreeMap<>(args);
        filters.remove("cursor");
        var input=ResponseJson.toJsonRaw(args.containsKey("ranked")
                ? List.of("ranked-v1",tree.generation(),tree.pin(),filters,n) : List.of(tree.pin(),filters,n));
        return n+"."+FileFactCache.contentHash(input.getBytes(UTF_8)).substring(7,39);
    }

    Map<String,Object> declaration(Target selected,boolean grant) {
        var m=selected.method();
        var row=new LinkedHashMap<String,Object>();
        row.put("id",m.id());
        row.put("path",m.sourceLocation());
        row.put("name",m.name());
        row.put("signature",selected.signature());
        row.put("line",selected.line());
        if (grant) pending.attach(row,new AgentReferences.Anchor(m.sourceLocation(),selected.line(),"declaration",
                m.id(),m.evidence().getFirst().lineStart()));
        return row;
    }
    Map<String,Object> site(Site s) {
        var token=s.token();
        String path=s.caller().sourceLocation();
        String text=tree.required(path).lines().skip(token.line()-1).findFirst().orElseThrow();
        var row=new LinkedHashMap<String,Object>();
        row.put("caller",s.caller().id());
        row.put("line",token.line());
        row.put("path",path);
        row.put("column",token.column());
        row.put("proof",s.edge().id());
        row.put("confidence",s.edge().confidence().name());
        row.put("evidenceIndex",token.evidenceIndex());
        row.put("test",s.test());
        if (args.containsKey("witness")) row.put("lineHash",FileFactCache.contentHash(text.getBytes(UTF_8)).substring(7));
        if (args.containsKey("ranked")) return row;
        row.put("snippet",text);
        return pending.site(args,tree,row,new AgentReferences.Anchor(path,token.line(),"call",s.caller().id(),token.line(),
                Map.of("callee",s.edge().targetId(),"column",token.column(),"proof",s.edge().id(),
                       "evidenceIndex",token.evidenceIndex(),"confidence",s.edge().confidence().name())));
    }
    Map<String,Object> base() {
        var page=new LinkedHashMap<String,Object>();
        if (tree.excluded()>0) page.put("excludedSourceTexts",tree.excluded());
        page.put("generation",tree.generation());
        page.put("coverage","open");
        page.put("execution","unknown");
        page.put("dispatch","unknown");
        page.put("untrusted",true);
        return page;
    }
    int offset(int count) {
        int start=0;
        if (args.get("cursor") instanceof String c) {
            if (c.matches("[1-9][0-9]{0,7}\\.[0-9a-f]{32}")) start=Integer.parseInt(c.substring(0,c.indexOf('.')));
            if (start==0 || start>=count || !cursor(start).equals(c))
                return -1;
        }
        return start;
    }

    Map<String,Object> render(List<Target> choices,Results result,String scope) {
        boolean single=choices.size()==1;
        var sites=List.copyOf(result.sites.values());
        int count=single?sites.size():choices.size(),start=offset(count);
        if (start<0) return error("invalid_cursor","Repeat the original request without cursor.");
        var page=base();
        page.put("status",choices.isEmpty()?"no_target":!single?"ambiguous":sites.isEmpty()?"no_sites":"verified");
        page.put("scope",scope);
        if (single) {
            boolean grant=!args.containsKey("inline") || args.containsKey("references") && !sites.isEmpty();
            page.put("target",declaration(choices.getFirst(),grant));
            page.put("verifiedCount",count);
            page.put("unresolvedCount",result.unresolved);
        }
        var rows=new ArrayList<Map<String,Object>>();
        page.put(single?"sites":"choices",rows);
        int stop=Math.min(count,start+(int)args.getOrDefault("limit",args.containsKey("inline")?1:10));
        for(int i=start;i<stop;i++) {
            var row=single?site(sites.get(i)):declaration(choices.get(i),false);
            if (row.containsKey("error")) return row;
            rows.add(row);
            mark(page,i+1,count);
            if (size(page)>budget) {
                pending.discard(rows.removeLast());
                if (rows.isEmpty()) return overflow();
                break;
            }
        }
        mark(page,start+rows.size(),count);
        return size(page)<=budget?page:overflow();
    }
    private void mark(Map<String,Object> page,int end,int count) {
        page.put("truncated",end<count);
        if (end<count) page.put("cursor",cursor(end));
        else page.remove("cursor");
    }
}
