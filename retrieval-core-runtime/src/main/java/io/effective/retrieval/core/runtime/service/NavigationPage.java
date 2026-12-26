package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;
import static io.effective.retrieval.core.runtime.service.AgentCallers.*;

final class NavigationPage {
    private final Map<String,Object> page=new LinkedHashMap<>();
    private final List<Supplier<Map<String,Object>>> items=new ArrayList<>();
    private final CallerPage render;
    private final Map<String,Object> args;
    private final int budget;
    private final String generation;
    private final AgentReferences.Pending pending;

    NavigationPage(Map<String,Object> args,ReferenceTree tree,AgentReferences.Pending pending,boolean change) {
        this.args=args;
        this.pending=pending;
        budget=(int)args.getOrDefault("maxBytes",8192)-GraphEvidence.overhead(args);
        var bound=new TreeMap<>(args);
        bound.put("operation",change?"find_change_tests":"navigate_java");
        render=new CallerPage(bound,tree,pending,budget);
        generation=tree.generation();
        page.put("generation",generation);
        page.put("execution","unknown");
        page.put("dispatch","unknown");
        page.put("coverage","open");
        page.put("untrusted",true);
        if (tree.excluded()>0) page.put("excludedSourceTexts",tree.excluded());
    }
    void add(Supplier<Map<String,Object>> row) {
        if (items.size()>=512) throw new IllegalArgumentException("navigation_limit");
        items.add(row);
    }
    // Indexed exactly like the ordinary path stream. Each direct site has already
    // passed the sibling test, declaration span and changed-target checks.
    private final Map<Integer,Site> direct=new LinkedHashMap<>();

    void addRoute(Site single,Supplier<Map<String,Object>> row) {
        if (single!=null) direct.put(items.size(),single);
        add(row);
    }

    private void supplement(List<Map<String,Object>> rows) {
        var first=new HashMap<String,Integer>();
        var groups=new HashMap<String,List<Map<String,Object>>>();
        for (var entry:direct.entrySet()) {
            var site=entry.getValue();
            String owner=site.caller().id();
            if (entry.getKey()<rows.size()) {
                first.putIfAbsent(owner,entry.getKey());
                continue;
            }
            Integer index=first.get(owner);
            if (index==null) continue;
            var group=groups.computeIfAbsent(owner,key->{
                var extra=new ArrayList<Map<String,Object>>();
                var copy=new LinkedHashMap<>(rows.get(index));
                copy.put("otherInvocations",extra);
                rows.set(index,copy);
                return extra;
            });
            var token=site.token();
            var edge=site.edge();
            group.add(Map.of("caller",owner,"id",edge.targetId(),"path",site.caller().sourceLocation(),
                    "line",token.line(),"column",token.column(),"evidenceIndex",token.evidenceIndex(),
                    "proof",edge.id(),"confidence",edge.confidence().name()));
            if (size(page)>budget) {
                group.removeLast();
                if (group.isEmpty()) rows.get(index).remove("otherInvocations");
                break;
            }
        }
    }

    void target(Target method) { page.put("target",render.declaration(method,true)); }
    void declaration(Target method,boolean grant) {
        add(()->{
            var row=render.declaration(method,grant);
            row.put("kind","declaration");
            return row;
        });
    }
    Map<String,Object> test(Artifact test,boolean grant) {
        var row=new LinkedHashMap<String,Object>();
        var e=test.evidence().getFirst();
        row.put("id",test.id());
        row.put("path",test.sourceLocation());
        row.put("line",e.lineStart());
        row.put("end",e.lineEnd());
        row.put("kind","test_declaration");
        if (grant) pending.attach(row,new AgentReferences.Anchor(test.sourceLocation(),e.lineStart(),"test",test.id(),e.lineStart()));
        return row;
    }
    Map<String,Object> call(Site site) {
        var row=render.site(site);
        row.put("id",site.edge().targetId());
        row.put("kind","invocation");
        return row;
    }
    Map<String,Object> unsupported() {
        items.clear();
        return answer("unsupported_proof","rows");
    }
    Map<String,Object> answer(String status,String key) {
        return finish(status,key,null,0);
    }
    Map<String,Object> finish(String status,String key,RecommendTestsResult leads,int unresolved) {
        page.put("status",status);
        page.put("unresolvedCount",unresolved);
        int start=0;
        if (args.get("cursor") instanceof String cursor) {
            if (cursor.matches("[1-9][0-9]{0,2}\\.[a-f0-9]{32}")) start=Integer.parseInt(cursor.substring(0,cursor.indexOf('.')));
            if (start<=0 || start>=items.size() || !cursor.equals(render.cursor(start)))
                return error("invalid_cursor","Repeat the selection without cursor.");
        }
        var rows=new ArrayList<Map<String,Object>>();
        page.put(key,rows);
        var suggestions=new ArrayList<Map<String,Object>>();
        if (leads!=null) {
            if (!generation.equals(leads.graphGenerationId()) || !generation.equals(leads.artifactGenerationId()))
                throw new IllegalArgumentException("recommendation_drift");
            page.put("suggestions",suggestions);
            page.put("suggestionsTruncated",false);
        }
        int end=Math.min(items.size(),start+(int)args.getOrDefault("limit",8));
        for(int i=start;i<end;i++) {
            int mark=pending.mark();
            rows.add(items.get(i).get());
            mark(i+1);
            if (size(page)>budget) {
                pending.rollback(mark);
                rows.removeLast();
                if (rows.isEmpty()) return overflow();
                break;
            }
        }
        mark(start+rows.size());
        if (leads!=null) {
            boolean limited=leads.truncated() || leads.radiusTruncated();
            for(var lead:Stream.concat(leads.directEvidenceTests().stream(),leads.extendedTests().stream()).toList()) {
                suggestions.add(Map.of("id",lead.testId(),"tier",lead.tier().label()));
                if (suggestions.size()>5 || size(page)>budget) {
                    suggestions.removeLast();
                    limited=true;
                    break;
                }
            }
            page.put("suggestionsTruncated",limited);
        }
        if (start==0 && rows.size()<items.size() && !direct.isEmpty()) supplement(rows);
        return size(page)<=budget?page:overflow();
    }
    private void mark(int end) {
        page.put("truncated",end<items.size());
        if (end<items.size()) page.put("cursor",render.cursor(end));
        else page.remove("cursor");
    }
}
