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
        if (page.candidates.isEmpty() && pending.isEmpty()
                && page.limits.stream().allMatch("less_specific_anchors"::equals)) concrete(handler,direct);
    }

    // Only supplement an empty legacy walk. A class declaration is not an override.
    private void concrete(Artifact handler,List<Link> calls) {
        var uses=syntax.receiverUses(handler,source(handler),graph::contains);
        if (uses.size()>128) {page.limits.add("concrete_uses");return;}
        int targets=0;
        for (var call:calls) {
            if (!call.targetId().startsWith("java.method:")) continue;
            var target=graph.artifact(call.targetId());
            if (owner(handler).equals(owner(target)) || !graph.contains("java.class:"+owner(target))) continue;
            if (++targets>8) {page.limits.add("concrete_targets");return;}
            if (!declared(target,"java.class")) continue;
            var sites=java.invocations(handler,source(handler),target,call);
            if (sites.isEmpty() || sites.size()!=call.evidence().size()) continue;
            var facts=syntax.inspect(target,source(target),graph::contains);
            if (facts.isEmpty() || !facts.get().concrete()) continue;
            var marker=directMarker(target,facts.get());
            if (marker==null) continue;
            for (var site:sites.stream().sorted(Comparator.comparingInt(InvocationProvider.Token::line)
                    .thenComparingInt(InvocationProvider.Token::column)).toList()) {
                if (!receiver(handler,target,uses,site)) continue;
                if (page.candidates.size()>=16) {page.limits.add("implementations");return;}
                var branch=new LinkedHashMap<String,Object>();
                branch.put("direct",marker);
                branch.put("dispatch","unknown");
                branch.put("service",member(target));
                branch.put("implementation",branch.get("service"));
                branch.put("call",page.location(handler.sourceLocation(),site.line(),"column",site.column(),
                        "caller",handler.id(),"callee",target.id(),"proof",call.id(),"confidence",call.confidence().name()));
                collect(target,facts.get(),branch,new ArrayList<>(),null,null);
                page.candidates.add(branch);
            }
        }
    }

    private boolean receiver(Artifact caller,Artifact target,List<ServiceSyntax.Use> uses,InvocationProvider.Token token) {
        var matched=uses.stream().filter(u->u.line()==token.line() && u.column()==token.column()).toList();
        if (matched.size()!=1) return false;
        var use=matched.getFirst();
        if (use.ambiguous() || !use.type().equals(owner(target)) || !use.operation().equals(target.name())) return false;
        String id="java.field:"+owner(caller)+"#"+use.field();
        if (!graph.contains(id)) return false;
        var field=graph.artifact(id);
        return caller.sourceLocation().equals(field.sourceLocation()) && declared(field,"java.class");
    }

    private Map<String,Object> directMarker(Artifact target,ServiceSyntax.Member facts) {
        String type="java.class:"+owner(target);
        if (edges(type,"declares",true).stream().filter(e->e.targetId().startsWith(
                "java.method:"+owner(target)+"#"+target.name()+"(")).count()!=1) return null;
        var bindings=edges(type,"configured_as",false);
        if (bindings.size()!=1) return null;
        var link=bindings.getFirst();
        var bean=graph.artifact(link.sourceId());
        if (!"spring.bean".equals(bean.kind()) || !production(bean)
                || !"role.service".equals(bean.fields().get("architecturalRole"))
                || !owner(target).equals(bean.fields().get("targetJavaQualifiedName"))
                || !target.sourceLocation().equals(bean.sourceLocation())) return null;
        witness(link,bean,target.sourceLocation());
        var markers=facts.annotations().stream().filter(m->m.name().equals(bean.fields().get("annotationType"))).toList();
        if (markers.size()!=1) return null;
        var marker=markers.getFirst();
        return page.location(target.sourceLocation(),marker.line(),"name",marker.name());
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
            map(key,field,op,paths,true,false);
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
            boolean direct=branch.containsKey("direct");
            var op=use.ambiguous()?null:operation(impl,calls,use,api,direct?facts.uses():List.of());
            boolean qualified=op==null && origin!=null && !use.ambiguous() && qualified(impl,api,calls,use);
            if (qualified) {
                op=page.location(path,use.line(),"name",use.operation(),"caller",impl.id(),"kind","source_observation",
                        "methodResolution","unresolved","hint","HEURISTIC");
                if (!graph.contains("springdata.repository:"+use.type())
                        && domainPath(graph.artifact(api),binding,op,paths)) continue;
            }
            if (op!=null && map(api,binding,op,paths,only!=null || qualified,direct)) continue;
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
                    var row=ServicePage.orderedFields(path);
                    row.put("via",via);
                    job.paths().add(row);
                }
            }
        }
    }
    private Map<String,Object> operation(Artifact impl,List<Link> calls,ServiceSyntax.Use use,String api,
                                         List<ServiceSyntax.Use> directUses) {
        String file=impl.sourceLocation();
        var op=page.location(file,use.line(),"name",use.operation(),"caller",impl.id());
        var same=calls.stream().filter(e->api.equals(e.targetId()) || e.targetId().startsWith("java.method:"+use.type()+"#"+use.operation()+"("))
                .filter(e->e.evidence().stream().anyMatch(v->file.equals(v.sourcePath())
                && Integer.valueOf(use.line()).equals(v.lineStart()) && v.lineStart().equals(v.lineEnd()))).toList();
        if (same.size()!=1) return null;
        Link edge=same.getFirst();
        if (api.equals(edge.targetId()) && (observation(edge,impl)
                ? edge.evidence().getFirst().snippet().startsWith(use.field()+"."+use.operation()+"(")
                : groupedHint(edge,impl,use.type(),directUses,calls))) {
            op.putAll(new TreeMap<>(Map.of("kind","source_observation","methodResolution","unresolved","hint","HEURISTIC")));
            return op;
        }
        if (!edge.targetId().startsWith("java.method:"+use.type()+"#"+use.operation()+"(")) return null;
        var target=graph.artifact(edge.targetId());
        if (!declared(target,"java.interface") || java.methodLine(target,source(target))<1) return null;
        var tokens=java.invocations(impl,source(impl),target,edge);
        if (tokens.stream().filter(t->t.line()==use.line() && t.column()==use.column()).count()!=1) return null;
        op.putAll(new TreeMap<>(Map.of("kind","stored_call","methodResolution","must","proof",edge.id(),
                "target",target.id(),"confidence",edge.confidence().name())));
        if (page.detailed) op.put("declaration",member(target));
        return op;
    }
    private boolean qualified(Artifact impl,String api,List<Link> calls,ServiceSyntax.Use use) {
        var hints=calls.stream().filter(e->api.equals(e.targetId())).toList();
        if (hints.size()!=1 || !observation(hints.getFirst(),impl)) return false;
        var evidence=hints.getFirst().evidence().getFirst();
        if (!syntax.qualifiedObservation(impl,source(impl),use,evidence)) return false;
        return calls.stream().filter(e->e!=hints.getFirst()).flatMap(e->e.evidence().stream())
                .noneMatch(e->e.lineStart()==null || e.lineEnd()==null
                        || e.lineStart()<=evidence.lineEnd() && e.lineEnd()>=use.line());
    }
    private Map<String,Object> table(Artifact entity,Link edge,ServiceSyntax.Tables.Location pos) {
        String path=entity.sourceLocation();
        var site=page.location(path,pos.tableLine(),"id",edge.targetId(),"mappingLine",witness(edge,entity,path));
        if (page.investigation) {
            tables.spelling(entity,source(entity),edge.targetId(),graph::contains)
                    .filter(s->s.location().entityLine()==pos.entityLine() && s.location().tableLine()>0)
                    .ifPresent(s->{
                        site.put("line",s.location().tableLine());
                        site.put("spelling",s.name());
                    });
        }
        return site;
    }
    private boolean domainPath(Artifact repo,Map<String,Object> field,Map<String,Object> op,List<Map<String,Object>> out) {
        if (!repo.id().equals("java.interface:"+repo.qualifiedName())) return false;
        var domain=factory.optionalServiceProvider(ServiceSyntax.Repository.class,"springdata.repository")
                .flatMap(provider->provider.domain(repo.qualifiedName(),source(repo))).orElse(null);
        if (domain==null || !graph.contains("jpa.entity:"+domain.entity())) return false;
        var parents=edges(repo.id(),"extends",true).stream()
                .filter(e->e.targetId().equals("external.java.type:"+domain.parent())).toList();
        if (parents.size()!=1) return false;
        var parent=parents.getFirst();
        String file=repo.sourceLocation();
        if (parent.confidence()!=Confidence.INFERRED || !parent.producer().equals(repo.producer())
                || !factory.ownsServiceEdge(parent.producer(),repo.kind(),"extends") || parent.evidence().size()!=1
                || !file.equals(parent.evidence().getFirst().sourcePath())) return false;
        var entity=graph.artifact("jpa.entity:"+domain.entity());
        var links=edges(entity.id(),"maps_to",true);
        if (!production(entity) || links.size()!=1 || !links.getFirst().targetId().startsWith("db.table:")) return false;
        var edge=links.getFirst();
        var pos=tables.explicitTableLiteral(entity,source(entity),edge.targetId(),graph::contains).orElse(null);
        if (pos==null) return false;
        if (page.paths>=16) {page.limits.add("paths");return true;}
        page.paths++;
        String path=entity.sourceLocation();
        var info=page.location(file,domain.line(),"id",repo.id(),"binding","declared_domain_only",
                "sql","unknown","backingStore","unknown");
        out.add(Map.of("repository",info,"entity",page.location(path,pos.entityLine(),"id",entity.id()),
                "table",table(entity,edge,pos),
                "operation",op,"field",field,"execution","unknown","dispatch","unknown"));
        return true;
    }
    // A merged type edge can corroborate separate source sites, never method resolution.
    static boolean groupedHint(Link edge,Artifact caller,String type,List<ServiceSyntax.Use> uses,List<Link> calls) {
        if (edge.evidence().size()<2 || edge.evidence().size()>128 || uses.isEmpty()) return false;
        var lines=new TreeSet<Integer>();
        for (var v:edge.evidence()) {
            if (!hint(edge,caller,v) || !caller.sourceLocation().equals(v.sourcePath())
                    || v.lineStart()==null || !v.lineStart().equals(v.lineEnd()) || !lines.add(v.lineStart())) return false;
            var matches=uses.stream().filter(u->u.type().equals(type) && v.lineStart()==u.line()).toList();
            if (matches.size()!=1 || matches.getFirst().ambiguous()) return false;
            var u=matches.getFirst();
            if (v.snippet()==null || !v.snippet().startsWith(u.field()+"."+u.operation()+"(")) return false;
        }
        for (var other:calls) {
            if (other==edge || !(other.targetId().equals(edge.targetId())
                    || other.targetId().startsWith("java.method:"+type+"#"))) continue;
            for (var v:other.evidence()) {
                if (v.lineStart()==null || v.lineEnd()==null) return false;
                var overlap=lines.ceiling(v.lineStart());
                if (overlap!=null && overlap<=v.lineEnd()) return false;
            }
        }
        return true;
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
    private boolean map(String api,Map<String,Object> field,Map<String,Object> op,List<Map<String,Object>> out,boolean exact,boolean direct) {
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
                var pos=direct?tables.explicitTableLiteral(entity,source(entity),edge.targetId(),graph::contains)
                        :tables.explicitTable(entity,source(entity),edge.targetId(),graph::contains);
                if (pos.isEmpty()) continue;
                if (page.paths>=16) {page.limits.add("paths");return true;}
                page.paths++;
                String path=entity.sourceLocation(),file=repo.sourceLocation();
                var info=page.location(file,witness(binding,repo,file),"id",id,"interface",key,"extension",entry.getValue());
                out.add(Map.of("repository",info,"entity",page.location(path,pos.get().entityLine(),"id",entity.id()),
                        "table",table(entity,edge,pos.get()),
                        "operation",op,"field",field,"execution","unknown","dispatch","unknown"));
                found=true;
            }
        }
        return found;
    }
}
