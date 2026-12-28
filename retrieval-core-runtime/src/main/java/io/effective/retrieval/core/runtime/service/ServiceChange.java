package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceReadModel;
import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentCallers.*;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;

/** One publication, direct declared callees only. Roles and endpoints never prove dispatch. */
record ServiceChange(CallerPage page,IncomingEvidence.View view,InvocationProvider provider,RetrievalRuntimeFactory factory) {
    boolean production(Artifact method,String kind) {
        if (!"java.method".equals(method.kind()) || !Boolean.FALSE.equals(method.fields().get("testScope"))
                || !(method.fields().get("containingType") instanceof String owner)
                || !method.qualifiedName().startsWith(owner+"#") || !method.id().equals("java.method:"+method.qualifiedName())
                || !GraphEvidence.exactId(method.id(),method.name()) || !view.contains(kind+":"+owner)) return false;
        var type=view.artifact(kind+":"+owner);
        return kind.equals(type.kind()) && owner.equals(type.qualifiedName()) && type.sourceLocation().equals(method.sourceLocation())
                && Boolean.FALSE.equals(type.fields().get("testScope"));
    }

    Map<String,Object> read(Target target,String scope) {
        var method=target.method();
        if (!production(method,"java.class")) return error("invalid_request","Select a production class method.");
        var answer=page.base();
        answer.put("target",page.declaration(target,false));
        answer.put("serviceChange",true);
        answer.put("evidenceRole",page.args().get("evidenceRole"));
        var eligible=new TreeMap<String,String>();
        var overrides=view.service(method.id(),"overrides",true);
        for(var edge:overrides) {
            var api=view.artifact(edge.targetId());
            if (edge.confidence()==Confidence.EXACT && method.name().equals(api.name()) && production(api,"java.interface"))
                eligible.merge(api.id(),edge.id(),(a,b)->a.compareTo(b)<=0?a:b);
        }
        answer.put("unsupportedOverrideCount",overrides.size()-eligible.size());
        var dispatch=page.args().containsKey("explainDispatch")?new DispatchEvidence(this,method):null;
        var admitted=new TreeMap<String,String>();
        eligible.entrySet().stream().limit(8).forEach(e->admitted.put(e.getKey(),e.getValue()));
        int excess=eligible.size()-admitted.size();
        if (dispatch!=null) excess+=dispatch.supplement(eligible.keySet(),admitted);
        answer.put("omittedContractCount",excess);
        var contracts=new ArrayList<Map<String,Object>>();
        answer.put("contracts",contracts);
        var targets=new ArrayList<Artifact>();
        targets.add(method);
        for(var entry:admitted.entrySet()) {
            var api=view.artifact(entry.getKey());
            int line=provider.methodLine(api,page.tree().required(api.sourceLocation()));
            if (line<1) throw new IllegalArgumentException("invalid_method");
            var declaration=page.declaration(new Target(api,line,api.qualifiedName().split("#",2)[1]),false);
            if (dispatch==null) declaration.put("override",entry.getValue());
            else dispatch.describe(api,declaration,entry.getValue());
            contracts.add(declaration);
            targets.add(api);
        }

        if (dispatch!=null) dispatch.counts(answer);
        return collect(answer,targets,scope,excess,dispatch);
    }

    private Map<String,Object> collect(Map<String,Object> answer,List<Artifact> targets,String scope,int excess,DispatchEvidence dispatch) {
        // Charge every raw proof across the batch before filtering scopes or touching caller sources.
        int remaining=10_000;
        var calls=new LinkedHashMap<Artifact,List<Link>>();
        for(var callee:targets) {
            var edges=view.incoming(callee.id(),"calls");
            for(var edge:edges) {
                remaining-=edge.evidence().size();
                if (remaining<0) throw new IllegalArgumentException("call_limit");
            }
            calls.put(callee,edges);
        }
        var controllers=new ArrayDeque<Site>();
        var tests=new ArrayDeque<Site>();
        var roles=new HashMap<String,Map<String,Object>>();
        int unresolved=0;
        for(var entry:calls.entrySet()) {
            var checked=verify(page.tree(),view,provider,entry.getKey(),scope,entry.getValue());
            unresolved+=checked.unresolved;
            // verify already orders by position within each caller and chooses the least proof.
            var ordered=new ArrayList<>(checked.sites.values());
            ordered.sort(Comparator.comparing(s->s.caller().id()));
            for(var site:ordered) {
                var role=roles.computeIfAbsent(site.caller().id(),id->{
                    if (roles.size()>=128) throw new IllegalArgumentException("caller_limit");
                    return classify(site.caller());
                });
                if (!role.isEmpty()) (site.test()?tests:controllers).add(site);
            }
        }
        answer.put("unresolvedCount",unresolved);
        var recovery=page.args().containsKey("recoverFrom")?new SourceRecovery(this,targets,scope,roles,controllers,tests):null;
        if (recovery!=null) recovery.reserve(answer);
        return render(answer,controllers,tests,roles,excess,dispatch,recovery);
    }

    private record Proof(String caller,String callee,String id) {
        Proof(Site site) { this(site.caller().id(),site.edge().targetId(),site.edge().id()); }
    }

    private Map<String,Object> render(Map<String,Object> answer,Deque<Site> controllers,Deque<Site> tests,
                                      Map<String,Map<String,Object>> roles,int excess,DispatchEvidence dispatch,SourceRecovery recovery) {
        int count=controllers.size()+tests.size();
        answer.put("roleCount",count);
        answer.put("status",count==0?"no_sites":"checked_sites");
        var rows=new ArrayList<Map<String,Object>>();
        answer.put("sites",rows);
        int limit=(int)page.args().getOrDefault("limit",10);
        boolean ranked=page.args().containsKey("ranked");
        int start=page.offset(count);
        if (start<0) return error("invalid_cursor","Repeat the original request without cursor.");
        Map<Proof,Integer> counts=Map.of();
        if (page.args().containsKey("witness")) {
            answer.put("witness",true);
            counts=new HashMap<>();
            for(var group:List.of(controllers,tests))
                for(var site:group) counts.merge(new Proof(site),1,Integer::sum);
        }
        if (ranked) {
            answer.put("ranked",true);
            answer.put("offset",start);
            RankedEvidence.seek(controllers,tests,roles,start);
        }
        for(int i=start;i<=Math.min(start+limit,count);i++) {
            if (i>start) {
                var site=RankedEvidence.take(controllers,tests,i-1);
                var row=page.site(site);
                if (!counts.isEmpty()) row.put("proofCount",counts.get(new Proof(site)));
                row.put("callee",site.edge().targetId());
                row.putAll(roles.get(site.caller().id()));
                if (dispatch!=null) dispatch.hint(site,row);
                if (site.test() && page.args().containsKey("testRoles"))
                    intent(row,site.caller(),view.artifact(site.edge().targetId()),site.token());
                rows.add(row);
            }
            mark(answer,i,count,excess,ranked);
            if (size(GraphEvidence.describe(page.args(),answer))>page.budget()) {
                if (i<=start+1) return error("response_limit","Increase maxBytes or narrow the role.");
                page.pending().discard(rows.removeLast());
                mark(answer,i-1,count,excess,ranked);
                break;
            }
        }
        return recovery==null?answer:recovery.render(answer,rows.size(),limit);
    }

    private void mark(Map<String,Object> answer,int end,int count,int excess,boolean ranked) {
        answer.put("omittedCount",count-end);
        answer.put("truncated",end<count || excess>0);
        if (ranked && end<count) answer.put("cursor",page.cursor(end));
        else answer.remove("cursor");
    }

    void intent(Map<String,Object> row,Artifact caller,Artifact target,InvocationProvider.Token token) {
        if (!Boolean.TRUE.equals(row.get("test")) || !page.args().containsKey("testRoles")) return;
        var role=provider.testRole(caller,page.tree().required(caller.sourceLocation()),target,token,row.containsKey("junitId"));
        row.put("testRole",role.role());
        row.put("testReason",role.reason());
    }

    Map<String,Object> classify(Artifact caller) {
        String source=page.tree().required(caller.sourceLocation());
        if (Boolean.TRUE.equals(caller.fields().get("testScope"))) {
            var siblings=view.siblings(caller.id());
            var identity=factory.optionalServiceProvider(TestIdentityProvider.class,"test.junit.method");
            if (siblings.size()==1 && identity.isPresent()) {
                var edge=siblings.getFirst();
                var test=view.artifact(edge.sourceId());
                if (view.outgoing(test.id(),"same_method_as",true).size()==1
                        && identity.get().matches(test,caller,edge,provider.methodLine(caller,source),provider.annotationNames(caller,source)))
                    return Map.of("kind","junit","junitId",test.id());
            }
            return Map.of("kind","test_source");
        }
        var annotations=provider.annotationNames(caller,source);
        var mapping=factory.optionalServiceProvider(ServiceSyntax.Mapping.class,"spring.endpoint")
                .flatMap(plugin->annotations.stream().filter(plugin::supports).min(String::compareTo));
        if (mapping.isEmpty() && !caller.qualifiedName().split("#",2)[0].endsWith("Controller")) return Map.of();
        var role=new LinkedHashMap<String,Object>();
        role.put("kind","controller");
        mapping.ifPresent(name->role.put("mapping",name));
        var bindings=view.service(caller.id(),"spring.endpoint.handled_by",false);
        if (bindings.size()==1 && bindings.getFirst().confidence()==Confidence.EXACT) {
            var endpoint=view.artifact(bindings.getFirst().sourceId());
            if ("spring.endpoint".equals(endpoint.kind()) && caller.sourceLocation().equals(endpoint.sourceLocation())
                    && view.service(endpoint.id(),"spring.endpoint.handled_by",true).size()==1) {
                var validator=new ServiceImpact();
                var methods=validator.values(EntrypointTraceReadModel.storedMethods(endpoint),true);
                var patterns=validator.values(EntrypointTraceReadModel.storedPatterns(endpoint),false);
                if (validator.unsupported==0)
                    role.put("operation",Map.of("id",endpoint.id(),"methods",List.copyOf(methods),"patterns",List.copyOf(patterns)));
            }
        }
        return role;
    }
}
