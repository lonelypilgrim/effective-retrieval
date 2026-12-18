package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import java.util.*;

final class ServicePage {
    final List<Map<String,Object>> candidates=new ArrayList<>();
    final Map<String,Object> data=new LinkedHashMap<>();
    final Set<String> limits=new TreeSet<>();
    final boolean detailed;
    int paths,stops;
    ServicePage(String route,String verb,boolean detailed,String generation) {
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
                "Check route, method and handler in trace_boundary_flow.");
        if (Boolean.TRUE.equals(args.get("compact"))) {
            data.put("compact",true);
            data.remove("endpoint");
            data.computeIfPresent("handler",(key,value)->locationOnly(value,"name"));
            candidates.replaceAll(ServicePage::compact);
        }
        while(true) {
            var response=GraphEvidence.describe(args,data);
            if (AgentLookup.size(response)<=32768) return response;
            if (dropDelegation()) {limits.add("bytes");continue;}
            if (candidates.size()<=1) return AgentLookup.error("response_limit","Inspect individual handlers and callers.");
            candidates.removeLast();
            limits.add("bytes");
        }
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
    private static Map<String,Object> compact(Map<String,Object> branch) {
        var paths=new ArrayList<Map<String,Object>>();
        for(Object item:(List<?>)branch.get("paths")) {
            var path=(Map<?,?>)item;
            var small=new LinkedHashMap<String,Object>(Map.of("repository",locationOnly(path.get("repository")),
                    "entity",locationOnly(path.get("entity")),
                    "operation",locationOnly(path.get("operation"),"name","kind","methodResolution","hint","target","confidence"),
                    "table",locationOnly(path.get("table"),"id","mappingLine"),
                    "dispatch",path.get("dispatch"),"execution",path.get("execution")));
            if (path.get("via") instanceof Map<?,?> via) {
                small.put("via",Map.of("dispatch",via.get("dispatch"),
                        "call",locationOnly(via.get("call"),"column","kind","methodResolution","confidence"),
                        "service",locationOnly(via.get("service"),"name"),
                        "implementation",locationOnly(via.get("implementation"),"name")));
            }
            paths.add(small);
        }
        var row=new LinkedHashMap<String,Object>(Map.of("implementation",locationOnly(branch.get("implementation"),"name"),
                "service",locationOnly(branch.get("service"),"name"),
                "call",locationOnly(branch.get("call"),"column","confidence","kind","methodResolution","hint"),
                "dispatch",branch.get("dispatch"),"paths",paths));
        if(branch.containsKey("inheritance")) row.put("inheritance",branch.get("inheritance"));
        return row;
    }
}
