package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import java.util.*;

final class ServicePage {
    final List<Map<String,Object>> candidates=new ArrayList<>();
    final Map<String,Object> data=new LinkedHashMap<>();
    final Set<String> limits=new TreeSet<>();
    final boolean detailed,investigation;
    int paths,stops;
    ServicePage(String route,String verb,boolean detailed,String generation) {
        this(route,verb,detailed,generation,false);
    }
    ServicePage(String route,String verb,boolean detailed,String generation,boolean investigation) {
        this.investigation=investigation;
        this.detailed=detailed;
        data.put("route",route);
        data.put("verb",verb);
        data.put("generation",generation);
        data.put("limits",limits);
        data.put("candidates",candidates);
        data.put("untrusted",true);
        data.put("execution","unknown");
        data.put("dispatch","unknown");
        data.put("coverage","open");
        if (detailed) data.put("evidencePaths",true);
    }
    EntrypointTraceResult.EntrypointCandidate anchor(EntrypointTraceResult result) {
        return anchor(result,id->false);
    }
    EntrypointTraceResult.EntrypointCandidate anchor(EntrypointTraceResult result,
                                                    java.util.function.Predicate<String> stored) {
        var envelope=result.envelope();
        if (envelope.freshnessState()!=GenerationFreshnessState.CURRENT)
            throw new IllegalArgumentException("stale_anchor");
        if (envelope.truncated() || envelope.pageInfo()==null || envelope.pageInfo().hasMore()) {
            limits.add("anchor_window");
            return null;
        }
        if (result.candidates().isEmpty()) return null;
        if (result.candidates().size()==1) return checked(result.candidates().getFirst());
        var literal=literal(result);
        if (literal==null || !stored.test(literal.artifactId())) {
            limits.add("multiple_anchors");
            return null;
        }
        limits.add("less_specific_anchors");
        return literal;
    }
    private EntrypointTraceResult.EntrypointCandidate literal(EntrypointTraceResult result) {
        String route=(String)data.get("route");
        if (route.contains("{") || route.contains("}")) return null;
        var ids=new HashSet<String>();
        EntrypointTraceResult.EntrypointCandidate winner=null;
        for(var row:result.candidates()) {
            if (!"spring.endpoint".equals(row.kind()) || !ids.add(row.artifactId())
                    || !route.equals(row.matchedString()) || row.specificityRank()<0) return null;
            if (row.specificityRank()==0) {
                if (winner!=null) return null;
                winner=row;
            }
        }
        return winner==null?null:checked(winner);
    }
    private EntrypointTraceResult.EntrypointCandidate checked(EntrypointTraceResult.EntrypointCandidate c) {
        var h=c.handler();
        return c.kind().equals("spring.endpoint") && c.matchedString().equals(data.get("route"))
                && c.httpMethods().contains(data.get("verb")) && h!=null && h.confidence()==Confidence.EXACT
                && "spring.endpoint.handled_by".equals(h.linkType())?c:null;
    }
    Map<String,Object> location(String path,int line,Object... fields) {
        if (!AgentFiles.relative(path) || line<1) throw new IllegalArgumentException("location");
        var row=new LinkedHashMap<String,Object>();
        row.put("path",path);
        row.put("line",line);
        if (detailed) {
            String p="/"+path, split="/src/main/java/";
            int i=p.indexOf(split);
            if (i>=0 && p.lastIndexOf(split)==i) row.put("modulePath",i==0?".":p.substring(1,i));
        }
        for(int i=0;i<fields.length;i+=2) row.put((String)fields[i],fields[i+1]);
        return row;
    }
    Map<String,Object> finish(String status) { return finish(status,Map.of()); }
    Map<String,Object> finish(String status,Map<String,Object> args) {
        data.put("status",status);
        data.put("next",status.equals("candidates")?"Inspect active wiring and repository configuration.":
                status.equals("no_anchor")?"Check the exact route template and verb. Try trace_boundary_flow if enabled. Open coverage cannot prove absence.":
                "Inspect the handler and its service calls in source. Static verification may be incomplete.");
        if (Boolean.TRUE.equals(args.get("investigation"))) return ServiceInvestigation.project(this,args);
        if (Boolean.TRUE.equals(args.get("compact"))) {
            data.put("compact",true);
            data.remove("endpoint");
            data.computeIfPresent("handler",(key,value)->locationOnly(value,"name"));
            candidates.replaceAll(ServicePage::compact);
        }
        while(true) {
            var response=GraphEvidence.describe(args,data);
            int size=AgentLookup.size(response);
            if (size<=32768) return withMethods(response,size);
            if (dropDelegation()) {limits.add("bytes");continue;}
            if (candidates.size()<=1) return AgentLookup.error("response_limit","Inspect individual handlers and callers.");
            candidates.removeLast();
            limits.add("bytes");
        }
    }

    // Summarize only the evidence that survived byte trimming. A client with a
    // 6 KiB display must not lose an otherwise usable reply to optional names.
    private Map<String,Object> withMethods(Map<String,Object> response,int size) {
        if (!(response.get("handler") instanceof Map<?,?> handler)) return response;
        var rows=new ArrayList<Map<String,Object>>();
        for (int i=0;i<candidates.size();i++) {
            var branch=candidates.get(i);
            var paths=(List<?>)branch.get("paths");
            for (int j=0;j<paths.size();j++) {
                var path=(Map<?,?>)paths.get(j);
                var service=path.get("via") instanceof Map<?,?> via?via:branch;
                var op=(Map<?,?>)path.get("operation");
                var table=(Map<?,?>)path.get("table");
                var call=(Map<?,?>)service.get("call");
                var row=new LinkedHashMap<String,Object>();
                row.put("handler",handler.get("name"));
                if (service!=branch) row.put("facade",implementation(branch));
                row.put("service",implementation(service));
                row.put("operation",op.get("name"));
                row.put("table",DatabaseTableIdentity.parse((String)table.get("id"),"indexed").table().normalized());
                row.put("serviceCall",call.containsKey("kind")?call.get("kind"):"stored_call");
                row.put("operationKind",op.get("kind"));
                if (path.get("repository") instanceof Map<?,?> repo)
                    for (var key:List.of("binding","sql","backingStore")) if (repo.containsKey(key)) row.put(key,repo.get(key));
                row.put("candidate",i);
                row.put("path",j);
                rows.add(row);
            }
        }
        if (rows.isEmpty()) return response;
        rows.sort(Comparator.comparing(r->!"stored_call".equals(r.get("operationKind"))));
        var result=new LinkedHashMap<>(response);
        result.put("methodChains",rows);
        return AgentLookup.size(result)<=(size<=6144?6144:32768)?result:response;
    }
    private static Object implementation(Map<?,?> branch) {
        return ((Map<?,?>)branch.get("implementation")).get("name");
    }
    private boolean dropDelegation() {
        for(var branch:candidates.reversed()) {
            if (branch.get("paths") instanceof List<?> paths && !paths.isEmpty()
                    && paths.getLast() instanceof Map<?,?> path && path.containsKey("via")) {
                paths.removeLast();
                return true;
            }
        }
        return false;
    }
    // Project only after ServiceWalk has verified the entire candidate. Never derive new facts.
    private static Map<String,Object> locationOnly(Object node,String... extra) {
        var source=(Map<?,?>)node;
        var result=new LinkedHashMap<String,Object>();
        result.put("path",Objects.requireNonNull(source.get("path")));
        result.put("line",Objects.requireNonNull(source.get("line")));
        for(String key:extra) if(source.containsKey(key)) result.put(key,source.get(key));
        return result;
    }
    // Map.of has process-dependent iteration order. Fix it before preserving insertion order.
    static LinkedHashMap<String,Object> orderedFields(Map<String,Object> fields) {
        return new LinkedHashMap<>(new TreeMap<>(fields));
    }
    static Map<String,Object> compact(Map<String,Object> branch) {
        var paths=new ArrayList<Map<String,Object>>();
        for(Object item:(List<?>)branch.get("paths")) {
            var path=(Map<?,?>)item;
            var small=orderedFields(Map.of("repository",locationOnly(path.get("repository"),"binding","sql","backingStore"),
                    "entity",locationOnly(path.get("entity")),
                    "operation",locationOnly(path.get("operation"),"name","kind","methodResolution","hint","target","confidence"),
                    "table",locationOnly(path.get("table"),"id","mappingLine"),
                    "dispatch",path.get("dispatch"),"execution",path.get("execution")));
            if (path.get("via") instanceof Map<?,?> via) {
                small.put("via",orderedFields(Map.of("dispatch",via.get("dispatch"),
                        "call",locationOnly(via.get("call"),"column","kind","methodResolution","confidence"),
                        "service",locationOnly(via.get("service"),"name"),
                        "implementation",locationOnly(via.get("implementation"),"name"))));
            }
            paths.add(small);
        }
        var row=orderedFields(Map.of("implementation",locationOnly(branch.get("implementation"),"name"),
                "service",locationOnly(branch.get("service"),"name"),
                "call",locationOnly(branch.get("call"),"column","confidence","kind","methodResolution","hint"),
                "dispatch",branch.get("dispatch"),"paths",paths));
        if(paths.stream().anyMatch(p->((Map<?,?>)p.get("repository")).containsKey("binding")))
            row.put("interfaceProof",locationOnly(branch.get("override"),"confidence"));
        if(branch.containsKey("direct")) row.put("direct",locationOnly(branch.get("direct"),"name"));
        if(branch.containsKey("inheritance")) row.put("inheritance",branch.get("inheritance"));
        return row;
    }
}
