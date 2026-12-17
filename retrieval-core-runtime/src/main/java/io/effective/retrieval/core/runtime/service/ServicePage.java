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
        var envelope=result.envelope();
        if (envelope.freshnessState()!=GenerationFreshnessState.CURRENT)
            throw new IllegalArgumentException("stale_anchor");
        if (envelope.truncated() || envelope.pageInfo()==null || envelope.pageInfo().hasMore()) {
            limits.add("anchor_window");
            return null;
        }
        if (result.candidates().size()!=1) {
            if (!result.candidates().isEmpty()) limits.add("multiple_anchors");
            return null;
        }
        var c=result.candidates().getFirst();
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
        var response=GraphEvidence.describe(args,data);
        while(AgentLookup.size(response)>32768) {
            if (candidates.size()<=1) return AgentLookup.error("response_limit","Inspect individual handlers and callers.");
            candidates.removeLast();
            limits.add("bytes");
        }
        return response;
    }
}
