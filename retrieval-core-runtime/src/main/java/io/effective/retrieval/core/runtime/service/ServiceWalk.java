package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import java.util.*;

final class ServiceWalk {
    private final ReferenceTree tree;
    private final IncomingEvidence.View graph;
    private final RetrievalRuntimeFactory factory;
    private final ServicePage page;
    private final InvocationProvider java;
    private final ServiceSyntax syntax;
    private final ServiceSyntax.Wiring wiring;
    private final ServiceSyntax.Tables tables;
    private record Pending(Artifact caller,Map<String,Object> call,List<Map<String,Object>> paths) {}
    private final List<Pending> pending=new ArrayList<>();
    private boolean delegating;
    private int remaining=32768;
    ServiceWalk(ReferenceTree tree,IncomingEvidence.View graph,RetrievalRuntimeFactory factory,ServicePage page) {
        this.tree=tree;
        this.graph=graph;
        this.factory=factory;
        this.page=page;
        java=factory.invocationProvider();
        syntax=factory.serviceProvider(ServiceSyntax.class,"java.method");
        wiring=factory.serviceProvider(ServiceSyntax.Wiring.class,"spring.endpoint");
        tables=factory.serviceProvider(ServiceSyntax.Tables.class,"jpa.entity");
    }
    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("unverified");
    }
    private String source(Artifact a) { return tree.required(a.sourceLocation()); }
    private List<Link> edges(String id,String kind,boolean outgoing) {
        var edges=graph.service(id,kind,outgoing);
        remaining-=edges.size();
        if (remaining<0 && delegating) {
            page.limits.add("delegation_edges");
            return List.of();
        }
        require(remaining>=0);
        edges.sort(Comparator.comparing(Link::id));
        return edges;
    }
    private int witness(Link edge,Artifact from,String path) {
        require(edge.sourceId().equals(from.id()) && edge.producer().equals(from.producer())
                && factory.ownsServiceEdge(edge.producer(),from.kind(),edge.type())
                && edge.confidence()==Confidence.EXACT && edge.evidence().size()==1);
        var e=edge.evidence().getFirst();
        require(edge.producer().equals(e.producer()) && path.equals(e.sourcePath()) && e.confidence()==Confidence.EXACT
                && Set.of(EvidencePrecision.EXACT_RANGE,EvidencePrecision.PARTIAL_LINE).contains(e.precision())
                && e.lineStart()>0 && e.lineEnd()>=e.lineStart() && e.lineEnd()<=tree.required(path).lines().count());
        return e.lineStart();
    }
    private static boolean production(Artifact a) {return Boolean.FALSE.equals(a.fields().get("testScope"));}
    private static String owner(Artifact a) {return (String)a.fields().get("containingType");}
    private Map<String,Object> member(Artifact a) {
        int line=java.methodLine(a,source(a));
        var e=a.evidence().getFirst();
        require(production(a) && line>0 && a.qualifiedName().startsWith(owner(a)+"#"));
        return page.location(a.sourceLocation(),line,"name",a.name(),"id",a.id(),"start",e.lineStart(),"end",e.lineEnd());
    }
    private boolean declared(Artifact a,String kind) {
        String id=kind+":"+owner(a);
        if (!graph.contains(id) || !production(a)) return false;
        var type=graph.artifact(id);
        if (!production(type) || !type.sourceLocation().equals(a.sourceLocation())) return false;
        var links=edges(a.id(),"declares",false);
        if (links.size()!=1 || !id.equals(links.getFirst().sourceId())) return false;
        int line=witness(links.getFirst(),type,a.sourceLocation());
        var e=a.evidence().getFirst();
        return line>=e.lineStart() && line<=e.lineEnd();
    }
    void start(EntrypointCandidate anchor) {
        direct(anchor);
        delegating=true;
        if (!pending.isEmpty()) delegate(graph.artifact(anchor.handler().artifactId()));
    }
    private void direct(EntrypointCandidate anchor) {
        var h=anchor.handler();
        var handler=graph.artifact(h.artifactId());
        var endpoint=graph.artifact(anchor.artifactId());
        var heads=edges(endpoint.id(),h.linkType(),true);
        require(heads.size()==1 && heads.getFirst().targetId().equals(handler.id())
                && endpoint.id().equals("spring.endpoint:"+handler.qualifiedName())
                && endpoint.producer().equals(h.producer()) && handler.sourceLocation().equals(h.sourcePath())
                && handler.sourceLocation().equals(endpoint.sourceLocation()) && declared(handler,"java.class"));
        var row=member(handler);
        require(row.get("start").equals(h.sourceLine()) && row.get("end").equals(h.sourceLineEnd())
                && witness(heads.getFirst(),endpoint,h.sourcePath())==h.sourceLine());
        page.data.put("handler",row);
        page.data.put("endpoint",endpoint.id());
        int targets=0;
        var direct=edges(handler.id(),"calls",true);
        for(var call:direct) {
            if (!call.targetId().startsWith("java.method:")) continue;
            var api=graph.artifact(call.targetId());
            if (!declared(api,"java.interface")) continue;
            if (++targets>8) {page.limits.add("interface_targets");break;}
            var sites=java.invocations(handler,source(handler),api,call);
            var signature=syntax.inspect(api,source(api),graph::contains);
            if (sites.size()!=call.evidence().size() || signature.isEmpty()) {
                page.limits.add("unverified_service_call");
                continue;
            }
            var sorted=sites.stream().sorted(Comparator.comparingInt(InvocationProvider.Token::line)
                    .thenComparingInt(InvocationProvider.Token::column)).toList();
            for(var edge:edges(api.id(),"overrides",false)) {
                if (page.candidates.size()>=16) {page.limits.add("implementations");return;}
                var impl=graph.artifact(edge.sourceId());
                var facts=syntax.inspect(impl,source(impl),graph::contains);
                if (!declared(impl,"java.class") || facts.isEmpty() || !facts.get().concrete()
                        || !impl.name().equals(api.name()) || !signature.get().signature().equals(facts.get().signature())) {
                    page.limits.add("unverified_override");
                    continue;
                }
                int line=witness(edge,impl,impl.sourceLocation());
                require(line>=impl.evidence().getFirst().lineStart() && line<=java.methodLine(impl,source(impl)));
                for(var site:sorted) {
                    if (page.candidates.size()>=16) {page.limits.add("implementations");return;}
                    var branch=new LinkedHashMap<String,Object>();
                    branch.put("dispatch","unknown");
                    branch.put("service",member(api));
                    branch.put("implementation",member(impl));
                    branch.put("call",page.location(h.sourcePath(),site.line(),"column",site.column(),"caller",handler.id(),
                            "callee",api.id(),"proof",call.id(),"confidence",call.confidence().name()));
                    branch.put("override",page.location(impl.sourceLocation(),line,"source",impl.id(),"target",api.id(),
                            "proof",edge.id(),"confidence","EXACT"));
                    collect(impl,facts.get(),branch,new ArrayList<>(),null,owner(api));
                    page.candidates.add(branch);
                }
            }
        }
        if (syntax instanceof ServiceSyntax.Generic plugin && direct.stream().anyMatch(e->e.targetId().startsWith("java.interface:"))) {
            var facts=syntax.inspect(handler,source(handler),graph::contains);
            if(facts.isEmpty()) return;
            int attempts=0;
            for(var use:facts.get().uses()) {
                if (++attempts>16 || page.candidates.size()>=16) {page.limits.add("inherited_sites");break;}
                if (use.ambiguous() || !plugin.unary(handler,source(handler),use)) continue;
                var matches=direct.stream().filter(e->e.targetId().equals("java.interface:"+use.type())
                        || e.targetId().startsWith("java.method:")).filter(e->e.evidence().stream()
                        .anyMatch(v->Integer.valueOf(use.line()).equals(v.lineStart()))).toList();
                if (matches.size()!=1) continue;
                var edge=matches.getFirst();
                var sites=edge.evidence().stream().filter(v->Integer.valueOf(use.line()).equals(v.lineStart())).toList();
                if (sites.size()!=1 || !edge.targetId().equals("java.interface:"+use.type())) continue;
                var site=sites.getFirst();
                if (hint(edge,handler,site) && handler.sourceLocation().equals(site.sourcePath())
                        && site.lineStart().equals(site.lineEnd()) && site.snippet().startsWith(use.field()+"."+use.operation()+"("))
                    inherited(handler,use,plugin);
            }
        }
    }
    private Artifact related(Artifact owner,String kind,boolean out,String prefix) {
        var links=edges(owner.id(),kind,out);
        if(links.size()!=1) return null;
        var edge=links.getFirst();
        var id=out?edge.targetId():edge.sourceId();
        if(!id.startsWith(prefix+":") || !graph.contains(id)) return null;
        var other=graph.artifact(id);
        var from=out?owner:other;
        if (!production(other) || edge.confidence()!=Confidence.EXACT) return null;
        witness(edge,from,from.sourceLocation());
        return other;
    }
    private ServiceSyntax.TypeSource input(Artifact a) { return new ServiceSyntax.TypeSource(a.qualifiedName(),source(a)); }
    private Artifact method(Artifact type,String name,int line) {
        var ids=edges(type.id(),"declares",true).stream().map(Link::targetId)
                .filter(id->id.startsWith("java.method:"+type.qualifiedName()+"#"+name+"(")).toList();
        if(ids.size()!=1) return null;
        var a=graph.artifact(ids.getFirst());
        return declared(a,type.kind()) && java.methodLine(a,source(a))==line?a:null;
    }
    private void inherited(Artifact handler,ServiceSyntax.Use use,ServiceSyntax.Generic plugin) {
        var port=graph.artifact("java.interface:"+use.type());
        if (!production(port)) return;
        var contract=related(port,"extends",true,"java.interface");
        if (contract==null) return;
        var child=related(port,"implements",false,"java.class");
        if (child==null) return;
        var base=related(child,"extends",true,"java.class");
        if (base==null || !contract.equals(related(base,"implements",true,"java.interface"))) return;
        var marker=related(contract,"extends",true,"java.interface");
        var b=plugin.bind(use.operation(),input(port),input(contract),input(child),input(base),
                Optional.ofNullable(marker).map(this::input),graph::contains).orElse(null);
        if(b==null) return;
        var api=method(contract,use.operation(),b.contractLine());
        var impl=method(b.override()?child:base,use.operation(),b.methodLine());
        String id="springdata.repository:"+b.repository(), key="java.interface:"+b.repository();
        if (api==null || impl==null || !graph.contains(id) || !graph.contains(key) || !production(graph.artifact(key))) return;
        var repo=graph.artifact(id);
        if (!plugin.accepts(b,input(graph.artifact(key)),graph::contains)) return;
        if (!b.entity().equals(repo.fields().get("entityType")) || !b.marker().equals(repo.fields().get("markerType"))) return;
        var branch=new LinkedHashMap<String,Object>();
        branch.put("dispatch","unknown");
        branch.put("call",page.location(handler.sourceLocation(),use.line(),"column",use.column(),"kind","source_observation",
                "methodResolution","unresolved","hint","HEURISTIC","caller",handler.id()));
        branch.put("service",member(api));
        branch.put("implementation",member(impl));
        String file=base.sourceLocation();
        branch.put("inheritance",Map.of("key",b.key(),"entity",b.entity(),"port",port.id(),
                "forward",page.location(child.sourceLocation(),b.forward()),"assignment",page.location(file,b.assignment())));
        var paths=new ArrayList<Map<String,Object>>();
        if (b.override()) {
            var facts=syntax.inspect(impl,source(impl),graph::contains);
            if(facts.isEmpty() || !facts.get().concrete()) return;
            collect(impl,facts.get(),branch,paths,key,null);
        } else {
            var field=page.location(file,b.declaration(),"id","java.field:"+base.qualifiedName()+"#"+b.field(),"type",b.marker());
            var op=page.location(file,b.invocation(),"caller",impl.id(),"name",b.operation(),"kind","source_observation",
                    "methodResolution","unresolved","hint","HEURISTIC");
            map(key,field,op,paths,true);
            branch.put("paths",paths);
        }
        if (!paths.isEmpty()) page.candidates.add(branch);
    }
    private void collect(Artifact impl,ServiceSyntax.Member facts,Map<String,Object> branch,
                         List<Map<String,Object>> paths,String only,String origin) {
        var stops=new ArrayList<Map<String,Object>>();
        String path=impl.sourceLocation();
        branch.put("paths",paths);
        if(page.detailed) {
            branch.put("stops",stops);
            var markers=new ArrayList<Map<String,Object>>();
            for(var m:facts.annotations()) wiring.marker(m.name()).ifPresent(name->{
                if (markers.size()<8) markers.add(page.location(path,m.line(),"name",name,"kind","source_observation"));
                else page.limits.add("wiring");
            });
            branch.put("wiring",Map.of("markers",markers,"status",markers.isEmpty()?"none_observed":"observed"));
        }
        var calls=edges(impl.id(),"calls",true);
        require(facts.uses().size()<=128);
        for(var use:facts.uses()) {
            String id="java.field:"+owner(impl)+"#"+use.field(), api="java.interface:"+use.type();
            if (only!=null && !only.equals(api)) continue;
            if (!graph.contains(id) || !graph.contains(api)) continue;
            var field=graph.artifact(id);
            if (!path.equals(field.sourceLocation()) || !declared(field,"java.class")
                    || !production(graph.artifact(api))) continue;
            var binding=page.location(path,use.declaration(),"id",id,"type",api);
            var op=use.ambiguous()?null:operation(impl,calls,use,api);
            if (op!=null && map(api,binding,op,paths,only!=null)) continue;
            if (origin!=null && op!=null && "stored_call".equals(op.get("kind")) && !origin.equals(use.type())
                    && !graph.contains("springdata.repository:"+use.type())) {
                if (pending.size()==16) page.limits.add("delegation_sites");
                else {
                    op.put("column",use.column());
                    pending.add(new Pending(impl,op,paths));
                }
            }
            String reason=op==null?"unverified_operation":"missing_mapping";
            page.limits.add(reason);
            if (!page.detailed) continue;
            if (page.stops++>=16) {page.limits.add("stops");continue;}
            stops.add(page.location(path,use.line(),"kind","unresolved","name",use.operation(),"field",binding,"reason",reason));
        }
        if(paths.isEmpty()) page.limits.add("missing_persistence_witness");
    }
    // Run after every direct path. A null origin prevents any further delegation.
    private void delegate(Artifact handler) {
        int remainingOverrides=32;
        for(var job:pending) {
            if (remaining<0) return;
            var api=graph.artifact((String)job.call().get("target"));
            var signature=syntax.inspect(api,source(api),graph::contains);
            if (signature.isEmpty()) continue;
            for(var edge:edges(api.id(),"overrides",false)) {
                if (page.paths>=16) {page.limits.add("paths");return;}
                if (remainingOverrides--==0) {page.limits.add("delegation_overrides");return;}
                var impl=graph.artifact(edge.sourceId());
                if (owner(job.caller()).equals(owner(impl)) || owner(handler).equals(owner(impl))
                        || !declared(impl,"java.class") || !impl.name().equals(api.name())
                        || edge.confidence()!=Confidence.EXACT) continue;
                var facts=syntax.inspect(impl,source(impl),graph::contains);
                if (facts.isEmpty() || !facts.get().concrete() || !signature.get().signature().equals(facts.get().signature())) continue;
                int line=witness(edge,impl,impl.sourceLocation());
                require(line>=impl.evidence().getFirst().lineStart() && line<=java.methodLine(impl,source(impl)));
                if (facts.get().uses().size()>128) {page.limits.add("delegation_uses");continue;}
                var via=new LinkedHashMap<String,Object>();
                via.put("dispatch","unknown");
                via.put("call",job.call());
                via.put("service",member(api));
                via.put("implementation",member(impl));
                via.put("override",page.location(impl.sourceLocation(),line,"source",impl.id(),"target",api.id(),
                        "proof",edge.id(),"confidence","EXACT"));
                var mapped=new ArrayList<Map<String,Object>>();
                // map() allocates each result from the shared page.paths counter, including multiple uses per worker.
                collect(impl,facts.get(),via,mapped,null,null);
                via.remove("paths");
                for (var path:mapped) {
                    var row=new LinkedHashMap<>(path);
                    row.put("via",via);
                    job.paths().add(row);
                }
            }
        }
    }
    private Map<String,Object> operation(Artifact impl,List<Link> calls,ServiceSyntax.Use use,String api) {
        String file=impl.sourceLocation();
        var op=page.location(file,use.line(),"name",use.operation(),"caller",impl.id());
        var same=calls.stream().filter(e->api.equals(e.targetId()) || e.targetId().startsWith("java.method:"+use.type()+"#"+use.operation()+"("))
                .filter(e->e.evidence().stream().anyMatch(v->file.equals(v.sourcePath())
                && Integer.valueOf(use.line()).equals(v.lineStart()) && v.lineStart().equals(v.lineEnd()))).toList();
        if (same.size()!=1) return null;
        Link edge=same.getFirst();
        if (api.equals(edge.targetId()) && observation(edge,impl) && edge.evidence().getFirst().snippet().startsWith(use.field()+"."+use.operation()+"(")) {
            op.putAll(Map.of("kind","source_observation","methodResolution","unresolved","hint","HEURISTIC"));
            return op;
        }
        if (!edge.targetId().startsWith("java.method:"+use.type()+"#"+use.operation()+"(")) return null;
        var target=graph.artifact(edge.targetId());
        if (!declared(target,"java.interface") || java.methodLine(target,source(target))<1) return null;
        var tokens=java.invocations(impl,source(impl),target,edge);
        if (tokens.stream().filter(t->t.line()==use.line() && t.column()==use.column()).count()!=1) return null;
        op.putAll(Map.of("kind","stored_call","methodResolution","must","proof",edge.id(),
                "target",target.id(),"confidence",edge.confidence().name()));
        if (page.detailed) op.put("declaration",member(target));
        return op;
    }
    static boolean observation(Link e,Artifact method) {
        return e.evidence().size()==1 && hint(e,method,e.evidence().getFirst());
    }
    private static boolean hint(Link e,Artifact method,Evidence v) {
        var f=e.fields();
        return e.producer().equals(method.producer()) && e.confidence()==Confidence.HEURISTIC
                && v.producer().equals(e.producer()) && v.precision()==EvidencePrecision.EXACT_RANGE && v.confidence()==e.confidence()
                && "declaring-class-fallback".equals(f.get("targetPrecision")) && f.get("targetPrecision").equals(f.get("resolutionStrategy"))
                && Integer.valueOf(0).equals(f.get("candidateCount")) && List.of().equals(f.get("candidateIds"))
                && "may".equals(f.get("targetResolution")) && "method".equals(f.get("callKind")) && "direct".equals(f.get("invocationForm"));
    }
    private boolean map(String api,Map<String,Object> field,Map<String,Object> op,List<Map<String,Object>> out,boolean exact) {
        var choices=new LinkedHashMap<String,Object>();
        choices.put(api,null);
        if (!exact) for(var edge:edges(api,"extends",false)) {
            if (!edge.sourceId().startsWith("java.interface:")) continue;
            var child=graph.artifact(edge.sourceId());
            if (production(child)) choices.put(child.id(),page.location(child.sourceLocation(),
                    witness(edge,child,child.sourceLocation()),"child",child.id(),"parent",api));
        }
        boolean found=false;
        for(var entry:choices.entrySet()) {
            String key=entry.getKey();
            String id="springdata.repository:"+key.substring("java.interface:".length());
            if (!graph.contains(id)) continue;
            var repo=graph.artifact(id);
            var links=edges(id,"repository_for_entity",true);
            if (!production(repo) || links.size()!=1 || !repo.sourceLocation().equals(graph.artifact(key).sourceLocation())) continue;
            var binding=links.getFirst();
            if (!binding.targetId().equals("jpa.entity:"+repo.fields().get("entityType"))) continue;
            var entity=graph.artifact(binding.targetId());
            if (!production(entity)) continue;
            for(var edge:edges(entity.id(),"maps_to",true)) {
                if (!edge.targetId().startsWith("db.table:")) continue;
                var pos=tables.explicitTable(entity,source(entity),edge.targetId(),graph::contains);
                if (pos.isEmpty()) continue;
                if (page.paths>=16) {page.limits.add("paths");return true;}
                page.paths++;
                String path=entity.sourceLocation(),file=repo.sourceLocation();
                var info=page.location(file,witness(binding,repo,file),"id",id,"interface",key,"extension",entry.getValue());
                out.add(Map.of("repository",info,"entity",page.location(path,pos.get().entityLine(),"id",entity.id()),
                        "table",page.location(path,pos.get().tableLine(),"id",edge.targetId(),"mappingLine",witness(edge,entity,path)),
                        "operation",op,"field",field,"execution","unknown","dispatch","unknown"));
                found=true;
            }
        }
        return found;
    }
}
