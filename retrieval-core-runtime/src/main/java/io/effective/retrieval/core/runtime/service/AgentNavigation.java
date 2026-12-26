package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.*;
import java.util.function.Function;
import static io.effective.retrieval.core.runtime.service.AgentCallers.*;

/** One checked observation for a file, test identity or bounded change walk. */
public record AgentNavigation(AgentReferences refs,AgentCallers callers,RetrievalRuntimeFactory factory,
                              Function<String,RecommendTestsResult> recommend) {
    public Map<String,Object> navigate(Map<String,Object> args) { return run(args,false); }
    public Map<String,Object> change(Map<String,Object> args) { return run(args,true); }

    static boolean valid(Map<String,Object> args,boolean change) {
        if (!GraphEvidence.valid(args,false) || args.containsKey("scope") || !(args.getOrDefault("limit",8) instanceof Integer n) || n>20) return false;
        if (change) return AgentCallers.valid(args);
        if (!Set.of("name","test","fileRef","cursor","limit","maxBytes","verification").containsAll(args.keySet())
                || args.containsKey("fileRef") && (!(args.get("fileRef") instanceof String f) || !f.matches("[a-f0-9]{32}"))
                || !args.containsKey("test") && !(args.containsKey("fileRef") && args.containsKey("name"))) return false;
        var copy=new HashMap<>(args);
        copy.remove("fileRef");
        if (args.containsKey("test")) {
            Object test=copy.remove("test");
            if (!AgentCallers.valid(Collections.singletonMap("name",test))) return false;
            if (!copy.containsKey("name")) copy.put("name",test);
        }
        return AgentCallers.valid(copy);
    }
    private Map<String,Object> run(Map<String,Object> args,boolean change) {
        if (!valid(args,change)) return AgentLookup.error("invalid_request",change?
                "Use name plus optional method filters.":"Use test or fileRef with name.");
        return refs.graph(args,(int)args.getOrDefault("maxBytes",8192),(tree,pending)->{
            var page=new NavigationPage(args,tree,pending,change);
            var walk=new Walk(tree,callers.view(tree),factory.invocationProvider(),factory,page);
            return change?walk.change(args,recommend):walk.navigate(pending.file(),(String)args.get("test"),(String)args.get("name"));
        });
    }

    private record Walk(ReferenceTree tree,IncomingEvidence.View view,InvocationProvider java,
                        RetrievalRuntimeFactory factory,NavigationPage page) {
        private Artifact sibling(Artifact test) {
            var edges=view.outgoing(test.id(),"same_method_as",true);
            if (edges.size()!=1) return null;
            var edge=edges.getFirst();
            var method=view.artifact(edge.targetId());
            String source=tree.required(method.sourceLocation());
            int line=java.methodLine(method,source);
            return factory.testIdentity().matches(test,method,edge,line,java.annotationNames(method,source))?method:null;
        }
        private List<Artifact> methods(String path,String test) {
            var selected=new ArrayList<Artifact>();
            for(var a:view.artifacts()) {
                if (path!=null && !path.equals(a.sourceLocation())) continue;
                if (test!=null ? !"test.junit.method".equals(a.kind()) || !test.equals(a.name()) && !test.equals(a.id())
                        : !"java.method".equals(a.kind())) continue;
                if (selected.size()>=128) throw new IllegalArgumentException("scope_limit");
                tree.required(a.sourceLocation());
                selected.add(view.artifact(a.id()));
            }
            selected.sort(Comparator.comparing(Artifact::id));
            return selected;
        }
        Map<String,Object> navigate(String file,String test,String name) {
            var selected=methods(file,test);
            if (test!=null) {
                if (selected.isEmpty()) return page.answer("no_confirmed_test","rows");
                if (selected.size()>1) {
                    selected.forEach(t->page.add(()->Map.of("id",t.id(),"path",t.sourceLocation())));
                    return page.answer("ambiguous","choices");
                }
                var t=selected.getFirst();
                var method=sibling(t);
                if (method==null) return page.answer("unsupported_proof","rows");
                page.add(()->page.test(t,true));
                if (name==null) return page.answer("verified","rows");
                selected=List.of(method);
            }
            var sites=new Results();
            int count=0;
            for(var method:selected) {
                if (test==null && method.name().equals(name)) {
                    int line=java.methodLine(method,tree.required(file));
                    if (line<1) return page.unsupported();
                    page.declaration(new Target(method,line,method.qualifiedName().split("#",2)[1]),true);
                    count++;
                }
                for(var edge:view.outgoing(method.id(),"calls",false)) {
                    var callee=view.artifact(edge.targetId());
                    if (!"java.method".equals(callee.kind())) continue;
                    if (!callee.name().equals(name)) continue;
                    if (!(method.fields().get("testScope") instanceof Boolean isTest) ||
                            java.methodLine(callee,tree.required(callee.sourceLocation()))<1) {
                        sites.unresolved++;
                        continue;
                    }
                    var tokens=java.invocations(method,tree.required(method.sourceLocation()),callee,edge);
                    sites.unresolved+=edge.evidence().size()-tokens.size();
                    for(var token:tokens) sites.add(new Site(method,edge,token,isTest));
                }
            }
            for(var site:sites.sites.values()) page.add(()->page.call(site));
            boolean empty=test==null && count==0 && sites.sites.isEmpty();
            return page.finish(empty?"no_sites":"verified","rows",null,sites.unresolved);
        }

        private record Route(Artifact test,List<Site> calls) {}
        Map<String,Object> change(Map<String,Object> args,Function<String,RecommendTestsResult> recommendations) {
            var choices=select(args,tree,view,java);
            if (choices.isEmpty()) return page.answer("no_target","choices");
            if (choices.size()>1) {
                choices.forEach(t->page.declaration(t,false));
                return page.answer("ambiguous","choices");
            }
            var target=choices.getFirst();
            Artifact changed=target.method();
            if (!Boolean.FALSE.equals(changed.fields().get("testScope"))) return page.answer("unsupported_proof","paths");
            page.target(target);
            var first=verify(tree,view,java,changed,"all");
            var routes=new ArrayList<Route>();
            var tests=new HashMap<String,Optional<Artifact>>();
            var bridges=new LinkedHashMap<String,Results>();
            int unresolved=first.unresolved;
            int attempts=0;
            for(var site:first.sites.values()) {
                if (site.test()) {
                    if (!add(tests,routes,List.of(site))) unresolved++;
                } else if (!site.caller().id().equals(changed.id())) {
                    bridges.put(site.caller().id(),null);
                    if (bridges.size()>32) throw new IllegalArgumentException("bridge_limit");
                }
            }
            for(var site:first.sites.values()) {
                if (!bridges.containsKey(site.caller().id())) continue;
                var incoming=bridges.get(site.caller().id());
                if (incoming==null) {
                    incoming=verify(tree,view,java,site.caller(),"tests");
                    bridges.put(site.caller().id(),incoming);
                    unresolved+=incoming.unresolved;
                }
                for(var before:incoming.sites.values()) {
                    if (++attempts>512) throw new IllegalArgumentException("pair_limit");
                    if (!add(tests,routes,List.of(before,site))) unresolved++;
                }
            }
            var used=new HashSet<String>();
            var later=new ArrayList<Route>();
            for(var route:routes) {
                if (used.add(route.test.id())) emit(route);
                else later.add(route);
            }
            later.forEach(this::emit);
            return page.finish(routes.isEmpty()?"no_sites":"verified","paths",recommendations.apply(changed.id()),unresolved);
        }
        private void emit(Route route) {
            page.addRoute(route.calls.size()==1?route.calls.getFirst():null,()->Map.of("test",page.test(route.test,true),"kind",route.calls.size()==1?"direct":"mediated",
                    "calls",route.calls.stream().map(page::call).toList()));
        }
        private boolean add(Map<String,Optional<Artifact>> tests,List<Route> routes,List<Site> path) {
            Site site=path.getFirst();
            String id=site.caller().id();
            var test=tests.computeIfAbsent(id,key->{
                if (tests.size()>=128) throw new IllegalArgumentException("test_limit");
                String q=site.caller().qualifiedName();
                String tid="test.junit.method:"+q.substring(0,q.indexOf('('));
                if (!view.contains(tid)) return Optional.empty();
                var candidate=view.artifact(tid);
                return site.caller().equals(sibling(candidate))?Optional.of(candidate):Optional.empty();
            });
            if (test.isEmpty()) return false;
            var evidence=test.get().evidence().getFirst();
            if (site.token().line()<evidence.lineStart() || site.token().line()>evidence.lineEnd()) return false;
            if (routes.size()>=512) throw new IllegalArgumentException("path_limit");
            routes.add(new Route(test.get(),path));
            return true;
        }
    }
}
