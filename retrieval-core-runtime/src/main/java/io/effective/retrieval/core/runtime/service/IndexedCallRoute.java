package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.util.*;
import java.util.function.Function;
import static io.effective.retrieval.core.runtime.service.AgentLookup.error;

/** A single strict request. Completeness applies only to stored calls in the searched levels. */
final class IndexedCallRoute {
    record Site(String caller,String callee,String proof,String confidence,String path,int line,int column) {
        Position position() {return new Position(path,line,column);}
    }
    private record Position(String path,int line,int column) {}
    private final Set<String> limits=new TreeSet<>();
    private final List<Site> sites=new ArrayList<>();
    private int remaining=4096;

    static boolean valid(Map<String,Object> args) {
        if (!args.keySet().equals(Set.of("indexedRoute","start","goals")) || !Boolean.TRUE.equals(args.get("indexedRoute"))
                || !(args.get("start") instanceof String s) || !(args.get("goals") instanceof List<?> pair)
                || pair.size()!=2 || !(pair.getFirst() instanceof String a) || !(pair.getLast() instanceof String b)
                || s.equals(a) || s.equals(b) || a.equals(b)) return false;
        for (var id:List.of(s,a,b)) if (ServiceImpact.selector(Map.of("id",id))==null) return false;
        return true;
    }

    Map<String,Object> read(Map<String,Object> args,AgentCallers callers,AgentProject project,
                            AgentReferences refs,RetrievalRuntimeFactory factory) {
        if (!valid(args)) return error("invalid_request","Pass indexedRoute true and three distinct Java method IDs using start and goals.");
        String start=(String)args.get("start");
        var goals=((List<?>)args.get("goals")).stream().map(String.class::cast).sorted().toList();
        return refs.graph(args,32768,(tree,pending)->{
            if (GenerationPublication.hasPredecessor(project.root(),tree.generation()))
                return error("full_index_required","Refresh the full publication before tracing routes.");
            var view=callers.view(tree);
            var provider=factory.invocationProvider().forRequest();
            return acquire(tree,view,provider,start,goals);
        });
    }

    Map<String,Object> acquire(ReferenceTree tree,IncomingEvidence.View view,InvocationProvider provider,
                               String start,List<String> goals) {
        for (String id:List.of(start,goals.getFirst(),goals.getLast())) {
            if (!view.contains(id) || !declared(view.artifact(id),tree,provider))
                return error("target_not_found","Select three current indexed method declarations.");
        }
        return search(tree.generation(),start,goals,id->collect(id,view,tree,provider));
    }

    private boolean declared(Artifact method,ReferenceTree tree,InvocationProvider provider) {
        return "java.method".equals(method.kind()) && method.id().equals("java.method:"+method.qualifiedName())
                && provider.methodLine(method,tree.required(method.sourceLocation()))>0;
    }

    List<Site> stop(String reason) { limits.add(reason); return List.of(); }
    boolean visit() {
        if (--remaining>=0) return true;
        stop("edge_limit");
        return false;
    }

    List<Site> collect(String id,IncomingEvidence.View view,ReferenceTree tree,InvocationProvider provider) {
        var links=view.service(id,"calls",true,this::visit);
        if (!limits.isEmpty()) return List.of();
        links.sort(Comparator.comparing(Link::id));
        var from=view.artifact(id);
        var result=new ArrayList<Site>();
        for (var link:links) {
            if (link.evidence().isEmpty() || !link.targetId().startsWith("java.method:")
                    || !view.contains(link.targetId()) || link.confidence()!=Confidence.EXACT && link.confidence()!=Confidence.INFERRED)
                return stop("unverified_call");
            if (sites.size()+result.size()+link.evidence().size()>128) return stop("site_limit");
            var target=view.artifact(link.targetId());
            if (!declared(target,tree,provider)) return stop("unverified_call");
            var tokens=provider.invocations(from,tree.required(from.sourceLocation()),target,link);
            // Invalidate earlier disputed sites even if this caller cannot supply a complete batch.
            var positions=new HashSet<Position>();
            for (var token:tokens) positions.add(new Position(from.sourceLocation(),token.line(),token.column()));
            if (sites.removeIf(s->positions.contains(s.position()))) return stop("site_conflict");
            if (tokens.size()!=link.evidence().size()) return stop("unverified_call");
            var seen=new HashSet<Integer>();
            for (var token:tokens.stream().sorted(Comparator.comparingInt(InvocationProvider.Token::line)
                    .thenComparingInt(InvocationProvider.Token::column)).toList()) {
                int i=token.evidenceIndex();
                if (i<0 || i>=tokens.size() || !seen.add(i) || token.line()<1 || token.column()<1)
                    return stop("unverified_call");
                result.add(new Site(id,target.id(),link.id(),link.confidence().name(),from.sourceLocation(),token.line(),token.column()));
            }
        }
        return result;
    }

    Map<String,Object> search(String generation,String start,List<String> goals,Function<String,List<Site>> expand) {
        var visited=new HashSet<String>();
        var positions=new HashSet<Position>();
        var level=Set.of(start);
        levels: for (int depth=0;depth<3 && !level.isEmpty() && limits.isEmpty();depth++) {
            var next=new TreeSet<String>();
            for (String id:level) {
                if (visited.size()==64) { stop("method_limit"); break levels; }
                visited.add(id);
                var batch=expand.apply(id);
                if (!limits.isEmpty()) break levels;
                if (sites.size()+batch.size()>128) { stop("site_limit"); break levels; }
                var conflicts=new HashSet<Position>();
                for (var site:batch) {
                    if (!id.equals(site.caller()) || !Set.of("EXACT","INFERRED").contains(site.confidence())) {
                        stop("unverified_call");
                        break levels;
                    }
                    if (!positions.add(site.position())) conflicts.add(site.position());
                    next.add(site.callee());
                }
                if (!conflicts.isEmpty()) {
                    sites.removeIf(s->conflicts.contains(s.position()));
                    stop("site_conflict");
                    break levels;
                }
                sites.addAll(batch);
            }
            if (!Collections.disjoint(next,goals)) break;
            next.removeAll(visited);
            level=next;
        }
        return finish(generation,start,goals);
    }

    private Map<String,Object> finish(String generation,String start,List<String> goals) {
        var observations=new ArrayList<Map<String,Object>>();
        var rows=new ArrayList<List<String>>();
        for (var site:sites) {
            int ordinal=rows.size();
            rows.add(List.of(site.caller(),site.callee(),Integer.toString(ordinal),site.confidence()));
            observations.add(ServicePage.orderedFields(Map.of("ordinal",ordinal,"caller",site.caller(),
                    "callee",site.callee(),"proof",site.proof(),"confidence",site.confidence(),
                    "path",site.path(),"line",site.line(),"column",site.column())));
        }
        var result=ServicePage.orderedFields(Map.of("generation",generation,"relation","calls","limit",3,
                "start",start,"goals",goals,"coverage","indexed","sourceComplete",false,
                "observations",observations,"limits",limits,"untrusted",true));
        if (limits.isEmpty()) {
            var route=AgentRoute.shortest(start,goals,rows);
            result.put("status",route==null?"absent":route.tied()?"tied":"unique");
            result.put("truncated",false);
            if (route!=null) {
                result.put("distance",route.path().size());
                if (!route.tied()) {
                    result.put("winner",route.path().getLast().get(1));
                    result.put("path",route.path().stream().map(r->Integer.valueOf(r.get(2))).toList());
                }
            }
            if (AgentLookup.size(result)<=32768) return result;
            limits.add("bytes");
            result.keySet().removeAll(List.of("winner","path","distance"));
        }
        result.put("status","incomplete");
        result.put("truncated",true);
        while (AgentLookup.size(result)>32768) {
            if (observations.isEmpty()) return error("response_limit","Inspect callers separately.");
            limits.add("bytes");
            observations.removeLast();
        }
        return result;
    }
}
