package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.InvocationProvider.*;
import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;

/** Deduplicate before either page is cut. Source rows never create links or grants. */
final class SourceRecovery {
    private record Key(String caller,String callee,int line,int column,String path) {
        static Key of(Artifact caller,String callee,Token token) {
            return new Key(caller.id(),callee,token.line(),token.column(),caller.sourceLocation());
        }
    }
    private final TreeMap<Key,Observation> additions=new TreeMap<>(Comparator.comparing(Key::caller)
            .thenComparing(Key::callee).thenComparingInt(Key::line).thenComparingInt(Key::column).thenComparing(Key::path));
    private final Map<String,Object> summary=new LinkedHashMap<>();
    private final List<Map<String,Object>> rows=new ArrayList<>();
    private final ServiceChange service;
    private final CallerPage page;
    private final Map<String,Map<String,Object>> roles;

    static boolean valid(Object input) {
        if (!(input instanceof List<?> ids) || ids.isEmpty() || ids.size()>8) return false;
        var seen=new HashSet<String>();
        for(var item:ids) {
            if (!(item instanceof String id) || !AgentCallers.validText(id) || !seen.add(id)) return false;
            int start=id.indexOf('#')+1,end=id.indexOf('(');
            if (end<=start || !GraphEvidence.exactId(id,id.substring(start,end))
                    || !id.substring(end+1,id.length()-1).matches("[\\p{javaJavaIdentifierPart}.,<>? &\\[\\]]*")) return false;
        }
        return true;
    }

    SourceRecovery(ServiceChange service,List<Artifact> targets,String scope,Map<String,Map<String,Object>> roles,
                   Collection<AgentCallers.Site> controllers,Collection<AgentCallers.Site> tests) {
        this.service=service;
        this.page=service.page();
        this.roles=roles;
        var ids=(List<?>)page.args().get("recoverFrom");
        var callers=new LinkedHashMap<Artifact,String>();
        var selected=new LinkedHashMap<Artifact,String>();
        for(var id:ids) {
            var caller=service.view().uniqueMethod((String)id);
            if (!(caller.fields().get("testScope") instanceof Boolean test)
                    || !scope.equals("all") && test!=scope.equals("tests")) throw new IllegalArgumentException("scope");
            callers.put(caller,null);
        }
        for(var target:targets) selected.put(service.view().uniqueMethod(target.id()),null);
        if (!(page.tree().loader() instanceof GraphEvidence evidence)) throw new IllegalArgumentException("unverified");
        var sources=new HashMap<String,String>();
        int remaining=2<<20;
        for(var methods:List.of(selected,callers)) for(var entry:methods.entrySet()) {
            String path=entry.getKey().sourceLocation();
            if (!sources.containsKey(path)) {
                var snapshot=evidence.bounded(path,Math.min(512*1024,remaining));
                remaining-=snapshot.size();
                sources.put(path,snapshot.text());
            }
            entry.setValue(sources.get(path));
        }
        var verified=new HashSet<Key>();
        for(var sites:List.of(controllers,tests)) for(var site:sites)
            verified.add(Key.of(site.caller(),site.edge().targetId(),site.token()));
        var supported=new HashSet<String>();
        for(var obs:service.provider().recover(callers,selected,service.view()::contains)) {
            var caller=obs.caller();
            if (!callers.containsKey(caller) || !selected.containsKey(obs.callee())) throw new IllegalArgumentException("scope");
            var key=Key.of(caller,obs.callee().id(),obs.token());
            if (verified.contains(key) || roles.computeIfAbsent(caller.id(),id->service.classify(caller)).isEmpty()) continue;
            additions.put(key,obs);
            if (additions.size()>128) throw new IllegalArgumentException("observation_limit");
            supported.add(caller.id());
        }
        summary.put("nominated",ids.size());
        summary.put("unsupported",ids.size()-supported.size());
        summary.put("total",additions.size());
        summary.put("omitted",additions.size());
        summary.put("sites",rows);
    }

    void reserve(Map<String,Object> answer) { answer.put("recovery",summary); }

    Map<String,Object> render(Map<String,Object> answer,int graphRows,int limit) {
        for(var entry:additions.entrySet()) {
            if (graphRows+rows.size()>=limit) break;
            var key=entry.getKey();
            var obs=entry.getValue();
            var row=new LinkedHashMap<String,Object>();
            row.put("origin","source");
            row.put("caller",key.caller());
            row.put("callee",key.callee());
            row.put("path",key.path());
            row.put("line",key.line());
            row.put("column",key.column());
            row.put("snippet",page.tree().required(key.path()).lines().skip(key.line()-1).findFirst().orElseThrow());
            row.put("test",obs.caller().fields().get("testScope"));
            row.putAll(roles.get(key.caller()));
            service.intent(row,obs.caller(),obs.callee(),obs.token());
            rows.add(row);
            summary.put("omitted",additions.size()-rows.size());
            if (size(GraphEvidence.describe(page.args(),answer))>page.budget()) {
                rows.removeLast();
                if (graphRows+rows.size()==0) return error("response_limit","Increase maxBytes or narrow the role.");
                summary.put("omitted",additions.size()-rows.size());
                break;
            }
        }
        return answer;
    }
}
