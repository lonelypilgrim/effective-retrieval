package io.effective.retrieval.core.runtime.service;

import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentCallers.*;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;

/** Checked direct calls with publication-local exclusion keys. Ranked pages support continuation without grants. */
final class RoleEvidence {
    private static final Set<String> KEYS=Set.of("name","id","verification","limit","maxBytes");
    private static final Map<String,String> SCOPES=Map.of("controller","production","test","tests","both","all");
    private record Position(String path,int line,int column) {}

    static Map<String,Object> read(Map<String,Object> args,AgentCallers callers,AgentReferences refs,RetrievalRuntimeFactory factory,Object owner) {
        var filters=new HashMap<>(args);
        boolean batch=args.containsKey("serviceChange");
        if (args.containsKey("witness") && (!Boolean.TRUE.equals(filters.remove("witness")) || !args.containsKey("ranked")))
            return error("invalid_request","Use witness=true with ranked=true and serviceChange.");
        if (args.containsKey("ranked")) {
            if (!Boolean.TRUE.equals(filters.remove("ranked")) || !batch || args.containsKey("recoverFrom"))
                return error("invalid_request","Use ranked=true with serviceChange without recoverFrom.");
            if (args.containsKey("cursor") && !validText(filters.remove("cursor")))
                return error("invalid_request","Use a ranked cursor string.");
        }
        if (args.containsKey("recoverFrom") && (!batch || !SourceRecovery.valid(filters.remove("recoverFrom"))))
            return error("invalid_request","Use recoverFrom with serviceChange and 1–8 distinct exact method IDs.");
        if (args.containsKey("explainDispatch") && (!Boolean.TRUE.equals(filters.remove("explainDispatch")) || !batch))
            return error("invalid_request","Use explainDispatch=true with serviceChange.");
        if (args.containsKey("testRoles") && (!Boolean.TRUE.equals(filters.remove("testRoles")) || !batch
                || "controller".equals(args.get("evidenceRole"))))
            return error("invalid_request","Use testRoles=true with serviceChange and test or both.");
        if (batch && (!Boolean.TRUE.equals(filters.remove("serviceChange")) || args.containsKey("known")))
            return error("invalid_request","Use serviceChange=true without known.");
        filters.keySet().removeAll(Set.of("generation","evidenceRole","known"));
        var known=new HashSet<Position>();
        if (!KEYS.containsAll(filters.keySet()) || !valid(filters) || !"sites".equals(args.get("verification"))
                || !(args.get("id") instanceof String id) || !GraphEvidence.exactId(id,(String)args.get("name"))
                || !validText(args.get("generation")) || !(args.get("evidenceRole") instanceof String role)
                || !SCOPES.containsKey(role) || !parse(args.getOrDefault("known",List.of()),known))
            return error("invalid_request","Use name, exact id, generation, verification=sites, evidenceRole and up to 32 known positions.");
        int budget=(int)args.getOrDefault("maxBytes",8192);
        return refs.graph(args,budget,owner,(tree,pending,memo)->{
            if (!tree.generation().equals(args.get("generation")))
                return error("evidence_unavailable","Refresh the generation and method selection.");
            var view=callers.view(tree);
            memo.require(view);
            var provider=memo.wrap(factory.invocationProvider().forRequest());
            var targets=select(args,tree,view,provider);
            if (targets.size()!=1 || !id.equals("java.method:"+targets.getFirst().method().qualifiedName()))
                return error("invalid_request","Select one exact published method.");
            var target=targets.getFirst();
            if (batch) return new ServiceChange(new CallerPage(args,tree,pending,budget),view,provider,factory)
                    .read(target,SCOPES.get(role));
            var checked=verify(tree,view,provider,target.method(),SCOPES.get(role));
            return render(new CallerPage(args,tree,pending,budget),target,checked,known);
        });
    }

    private static boolean parse(Object raw,Set<Position> known) {
        if (!(raw instanceof List<?> list) || list.size()>32) return false;
        for(var item:list) {
            if (!(item instanceof Map<?,?> tuple) || tuple.size()!=3
                    || !(tuple.get("path") instanceof String path) || !validText(path) || !AgentFiles.relative(path)
                    || !(tuple.get("line") instanceof Integer line) || line<1
                    || !(tuple.get("column") instanceof Integer column) || column<1) return false;
            known.add(new Position(path,line,column));
        }
        return true;
    }

    private static Map<String,Object> render(CallerPage page,Target target,Results checked,Set<Position> known) {
        var args=page.args();
        int limit=(int)args.getOrDefault("limit",10);
        int count=0,excluded=0;
        var selected=new ArrayList<Site>();
        for(var site:checked.sites.values()) {
            if (!site.test() && !site.caller().qualifiedName().split("#",2)[0].endsWith("Controller")) continue;
            count++;
            if (known.contains(new Position(site.caller().sourceLocation(),site.token().line(),site.token().column()))) excluded++;
            else if (selected.size()<limit) selected.add(site);
        }
        var answer=page.base();
        answer.put("target",page.declaration(target,false));
        answer.put("evidenceRole",args.get("evidenceRole"));
        answer.put("roleCount",count);
        answer.put("excludedCount",excluded);
        answer.put("unresolvedCount",checked.unresolved);
        var rows=new ArrayList<Map<String,Object>>();
        answer.put("sites",rows);
        answer.put("status",selected.isEmpty()?"no_sites":"checked_sites");
        // Grow a prefix only. Never materialize a page of oversized source lines.
        for(int i=0;i<=selected.size();i++) {
            if (i>0) rows.add(page.site(selected.get(i-1)));
            int omitted=count-excluded-i;
            answer.put("omittedCount",omitted);
            answer.put("truncated",omitted>0);
            if (size(GraphEvidence.describe(args,answer))>page.budget()) {
                if (i<=1) return error("response_limit","Increase maxBytes or narrow the role.");
                rows.removeLast();
                answer.put("omittedCount",omitted+1);
                answer.put("truncated",true);
                break;
            }
        }
        return answer;
    }
}
