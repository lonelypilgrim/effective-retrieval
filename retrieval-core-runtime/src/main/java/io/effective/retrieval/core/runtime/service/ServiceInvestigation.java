package io.effective.retrieval.core.runtime.service;

import java.util.*;

/** A strict projection of checked paths. No binding or selection decisions here. */
final class ServiceInvestigation {
    private ServiceInvestigation() {}

    static Map<String,Object> project(ServicePage page,Map<String,Object> args) {
        var result=new LinkedHashMap<>(page.data);
        result.put("investigation",true);
        result.put("sql","unknown");
        result.put("backingStore","unknown");
        result.put("observedBranches",page.candidates.size());
        var shown=new ArrayList<Map<String,Object>>();
        result.put("candidates",shown);
        int count=0;
        for (var branch:page.candidates) {
            shown.add(branch(page,branch,shown.size()));
            count+=((List<?>)branch.get("paths")).size();
        }
        result.put("observedPaths",count);
        int omitted=0;
        while (true) {
            result.put("omittedBranches",page.candidates.size()-shown.size());
            result.put("omittedPaths",omitted);
            var response=GraphEvidence.describe(args,result);
            if (AgentLookup.size(response)<=6144) return response;
            if (shown.size()<=1)
                return AgentLookup.error("response_limit","Retry the standard trace for a larger response.");
            omitted+=((List<?>)shown.removeLast().get("paths")).size();
            page.limits.add("bytes");
        }
    }

    static Map<String,Object> branch(ServicePage page,Map<String,Object> branch,int index) {
        var compact=ServicePage.compact(branch);
        var paths=(List<?>)branch.get("paths");
        var projected=new ArrayList<Map<String,Object>>();
        for (int i=0;i<paths.size();i++) {
            var path=(Map<?,?>)paths.get(i);
            var small=(Map<?,?>)((List<?>)compact.get("paths")).get(i);
            projected.add(join(page,branch,path,small,index,i));
        }
        compact.put("paths",projected);
        return compact;
    }

    private static Map<String,Object> join(ServicePage page,Map<String,Object> branch,Map<?,?> path,
                                            Map<?,?> small,int index,int ordinal) {
        var row=new LinkedHashMap<String,Object>();
        small.forEach((k,v)->row.put((String)k,v));
        row.put("ref",ServicePage.orderedFields(Map.of("branch",index,"path",ordinal)));
        var table=(Map<?,?>)path.get("table");
        if (table.get("spelling") instanceof String spelling) {
            var service=path.get("via") instanceof Map<?,?> via?via:branch;
            var op=(Map<?,?>)path.get("operation");
            row.put("answer",ServicePage.orderedFields(Map.of(
                    "verb",page.data.get("verb"),"route",page.data.get("route"),
                    "handler",((Map<?,?>)page.data.get("handler")).get("name"),
                    "service",((Map<?,?>)service.get("implementation")).get("name"),
                    "operation",op.get("name"),"operationKind",op.get("kind"),
                    "repository",((Map<?,?>)path.get("repository")).get("id"),"table",spelling)));
        } else page.limits.add("table_spelling_unavailable");
        return row;
    }
}
