package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import java.util.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceReadModel;
import static io.effective.retrieval.core.runtime.service.AgentLookup.error;

/** Incoming links only nominate possible callers. The ordinary forward trace supplies every reported fact. */
final class ServiceImpact {
    final Set<Lead> leads=new LinkedHashSet<>();
    final Set<String> limits=new TreeSet<>();
    final List<Map<String,Object>> rows=new ArrayList<>();
    int unsupported,unresolved;
    private int lists=256,remaining=4096;

    static Map<String,Object> selector(Map<String,Object> args) {
        if (!"strict".equals(args.getOrDefault("verification","strict"))) return null;
        var filter=new HashMap<>(args);
        filter.remove("verification");
        if (filter.containsKey("references") &&
                (!Boolean.TRUE.equals(filter.remove("references")) || !filter.containsKey("id"))) return null;
        if (filter.size()==1 && filter.get("id") instanceof String id) {
            int start=id.indexOf('#')+1, end=id.indexOf('(');
            if (start<=0 || end<=start || end-start>1024) return null;
            String name=id.substring(start,end);
            if (!GraphEvidence.exactId(id,name)) return null;
            filter.put("name",name);
        } else if (!filter.keySet().equals(Set.of("name","path","line"))
                || !(filter.get("name") instanceof String name) || !GraphEvidence.identifier(name)) return null;
        return AgentCallers.valid(filter)?filter:null;
    }

    record Lead(String verb,String route,String endpoint,String handler,String declaration,String proof,
                String confidence,String bridge) {
        private static boolean same(Object actual,String id) {
            return actual instanceof Map<?,?> m && id.equals(m.get("id"));
        }
        boolean matches(String target,ServicePage page,Map<String,Object> row) {
            if (!verb.equals(page.data.get("verb")) || !route.equals(page.data.get("route"))
                    || !endpoint.equals(page.data.get("endpoint")) || !same(page.data.get("handler"),handler)
                    || !same(row.get("implementation"),target) || !same(row.get("service"),declaration)
                    || !(row.get("call") instanceof Map<?,?> call) || !proof.equals(call.get("proof"))
                    || !handler.equals(call.get("caller")) || !declaration.equals(call.get("callee"))
                    || !confidence.equals(call.get("confidence"))) return false;
            if (bridge==null) return target.equals(declaration) && row.get("direct") instanceof Map && !row.containsKey("override");
            return !row.containsKey("direct") && row.get("override") instanceof Map<?,?> edge && bridge.equals(edge.get("proof"))
                    && target.equals(edge.get("source")) && declaration.equals(edge.get("target"))
                    && "EXACT".equals(edge.get("confidence"));
        }
    }
    void reject(String reason) { unsupported++; limits.add(reason); }
    boolean reserve(boolean list) {
        if ((list ? --lists : --remaining)>=0) return true;
        limits.add("graph_limit");
        return false;
    }
    private boolean stopped() { return limits.contains("graph_limit") || limits.contains("lead_limit"); }
    List<Link> links(IncomingEvidence.View view,String id,String relation,boolean outgoing) {
        if (stopped() || !reserve(true)) return List.of();
        var edges=view.service(id,relation,outgoing,()->reserve(false));
        if (edges.size()>1) edges.sort(Comparator.comparing(Link::id));
        return edges;
    }
    void offer(Lead lead) {
        if (leads.size()==32 && !leads.contains(lead)) limits.add("lead_limit");
        else leads.add(lead);
    }
    Set<String> values(Object raw,boolean verb) {
        var result=new TreeSet<String>();
        if (!(raw instanceof List<?> list) || list.isEmpty() || list.size()>64) reject("unsupported_mapping");
        else for (Object value:list) {
            if (value instanceof String s && (verb ? AgentServicePaths.VERBS.contains(s)
                    : s.matches("/[A-Za-z0-9_./{}-]{0,511}"))) result.add(s);
            else reject("unsupported_mapping");
        }
        return result;
    }
    private void collect(IncomingEvidence.View view,String id,String bridge) {
        for (var call:links(view,id,"calls",false)) {
            if (stopped()) return;
            if (call.confidence()!=Confidence.EXACT && call.confidence()!=Confidence.INFERRED) {
                reject("unsupported_call");
                continue;
            }
            var bindings=links(view,call.sourceId(),"spring.endpoint.handled_by",false);
            if (stopped()) return;
            if (bindings.isEmpty()) reject("non_handler");
            for (var binding:bindings) {
                var endpoint=view.artifact(binding.sourceId());
                if (!endpoint.kind().equals("spring.endpoint") || binding.confidence()!=Confidence.EXACT) {
                    reject("unsupported_endpoint");
                    continue;
                }
                var verbs=values(EntrypointTraceReadModel.storedMethods(endpoint),true);
                var routes=values(EntrypointTraceReadModel.storedPatterns(endpoint),false);
                for (String verb:verbs) for (String route:routes) {
                    offer(new Lead(verb,route,endpoint.id(),call.sourceId(),id,call.id(),call.confidence().name(),bridge));
                    if (stopped()) return;
                }
            }
        }
    }
    private void confirm(Lead lead,String target,ServicePage page) {
        int before=rows.size();
        for (int i=0;i<page.candidates.size();i++) {
            var raw=page.candidates.get(i);
            if (!lead.matches(target,page,raw)) continue;
            var row=ServiceInvestigation.branch(page,raw,i);
            for (String key:List.of("route","verb","endpoint","handler")) row.put(key,page.data.get(key));
            for (String key:List.of("call","service","implementation","override")) if (raw.containsKey(key)) row.put(key,raw.get(key));
            rows.add(row);
        }
        limits.addAll(page.limits);
        if (rows.size()==before) { unresolved++; limits.add("unresolved_forward"); }
    }
    Map<String,Object> run(AgentServicePaths paths,ReferenceTree tree,Map<String,Object> args,Map<String,Object> filter,
                           AgentReferences.Pending pending) {
        var view=paths.callers().view(tree);
        var selected=AgentCallers.select(filter,tree,view,paths.factory().invocationProvider());
        if (selected.size()>1) return error("ambiguous_target","Use one exact method id.");
        if (selected.isEmpty()) return error("target_not_found","Check the current method id or declaration name, path and line.");
        var target=selected.getFirst();
        var method=target.method();
        if (!Boolean.FALSE.equals(method.fields().get("testScope"))
                || !view.contains("java.class:"+method.fields().get("containingType")))
            return error("target_not_found","Check the current method id or declaration name, path and line.");
        collect(view,method.id(),null);
        for (var edge:links(view,method.id(),"overrides",true)) {
            if (stopped()) break;
            var api=view.artifact(edge.targetId());
            if (edge.confidence()!=Confidence.EXACT || !"java.method".equals(api.kind())
                    || !view.contains("java.interface:"+api.fields().get("containingType"))) reject("unsupported_override");
            else collect(view,api.id(),edge.id());
        }
        for (var lead:leads.stream().limit(8).toList())
            confirm(lead,method.id(),paths.walk(tree,view,lead.route(),lead.verb(),false,true));
        var declaration=ServicePage.orderedFields(Map.of(
                "id",method.id(),"path",method.sourceLocation(),"line",target.line()));
        if (args.containsKey("references")) {
            pending.attach(declaration,new AgentReferences.Anchor(method.sourceLocation(),target.line(),
                    "declaration",method.id(),method.evidence().getFirst().lineStart()));
            if (!declaration.containsKey("sourceRef"))
                return error("references_unavailable","Select open_source or cite_source in this session.");
        }
        return finish(args,tree.generation(),declaration);
    }
    Map<String,Object> finish(Map<String,Object> args,String generation,Map<String,Object> target) {
        if (leads.size()>8) limits.add("forward_limit");
        var result=ServicePage.orderedFields(Map.of("generation",generation,"target",target,"limits",limits,
                "unsupported",unsupported,"unresolved",unresolved,"unexamined",Math.max(0,leads.size()-8),
                "coverage","open","untrusted",true,"candidates",rows,"status",rows.isEmpty()?"no_candidates":"candidates"));
        for (String key:List.of("dispatch","execution","sql","backingStore")) result.put(key,"unknown");
        result.put("next",rows.isEmpty()?"Inspect callers of the implementation and its interfaces. Static coverage is open.":
                "Check static candidates against active wiring. Other callers may exist.");
        int total=rows.size();
        while (true) {
            result.put("omitted",total-rows.size());
            var response=GraphEvidence.describe(args,result);
            if (AgentLookup.size(response)<=6144) return response;
            if (rows.size()<=1) return error("response_limit","Inspect callers individually.");
            rows.removeLast();
            limits.add("bytes");
        }
    }
}
