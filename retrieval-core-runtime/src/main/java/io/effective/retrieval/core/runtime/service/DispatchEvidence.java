package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import java.util.*;

/** Bounded direct memberships of this publication only. Never add a graph link. */
final class DispatchEvidence {
    private final ServiceChange service;
    private final Artifact selected;
    private final IncomingEvidence.View view;
    private final ServiceSyntax.Dispatch syntax;
    private final java.util.function.BiPredicate<String,String> wiring;
    private final Map<String,String> supplements=new TreeMap<>();
    private int visits, incoming, skippedPorts, skippedClasses;

    DispatchEvidence(ServiceChange service,Artifact selected) {
        this.service=service;
        this.selected=selected;
        view=service.view();
        syntax=service.factory().serviceProvider(ServiceSyntax.class,"java.method").dispatch().orElseThrow();
        wiring=service.factory().serviceProvider(ServiceSyntax.Wiring.class,"spring.endpoint").injection().orElseThrow();
    }

    private static String owner(Artifact method) { return (String)method.fields().get("containingType"); }
    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("evidence_unavailable");
    }
    private List<Link> memberships(String id,boolean outgoing) {
        var edges=view.service(id,"implements",outgoing,()->{
            require(++visits<=10_000);
            return true;
        });
        if (outgoing) require(edges.size()<=64);
        else require((incoming+=edges.size())<=128);
        return edges;
    }

    private String source(Artifact method) { return service.page().tree().required(method.sourceLocation()); }
    private boolean matches(Artifact method,String port) {
        return method.qualifiedName().equals(owner(method)+"#"+selected.name()+"()")
                && syntax.matches(method,source(method),port,view::contains);
    }
    private boolean exact(Link edge) {
        if (edge.confidence()!=Confidence.EXACT || !edge.id().equals(edge.sourceId()+":implements:"+edge.targetId())
                || !edge.sourceId().startsWith("java.class:") || !edge.targetId().startsWith("java.interface:")
                || !service.factory().ownsServiceEdge(edge.producer(),"java.class","implements")) return false;
        var type=view.artifact(edge.sourceId());
        return edge.producer().equals(type.producer()) && edge.evidence().size()==1
                && edge.evidence().getFirst().confidence()==Confidence.EXACT
                && edge.producer().equals(edge.evidence().getFirst().producer())
                && type.sourceLocation().equals(edge.evidence().getFirst().sourcePath());
    }
    private Artifact declaration(String typeId,String kind) {
        var type=view.artifact(typeId);
        String name=type.qualifiedName();
        if (!typeId.equals(kind+":"+name) || !kind.equals(type.kind())
                || !Boolean.FALSE.equals(type.fields().get("testScope"))) return null;
        for(String other:List.of("java.class","java.interface","java.record","java.enum","java.annotation"))
            if (!kind.equals(other) && view.contains(other+":"+name)) return null;
        String id="java.method:"+name+"#"+selected.name()+"()";
        if (!view.contains(id)) return null;
        var method=view.artifact(id);
        return selected.name().equals(method.name()) && name.equals(owner(method))
                && service.production(method,kind)?method:null;
    }

    int supplement(Set<String> published,TreeMap<String,String> admitted) {
        String type="java.class:"+owner(selected);
        for(var edge:memberships(type,true)) {
            var api=exact(edge)?declaration(edge.targetId(),"java.interface"):null;
            if (api!=null && published.contains(api.id())) continue;
            if (api==null || !selected.equals(declaration(type,"java.class"))
                    || !matches(api,"") || !matches(selected,owner(api))) skippedPorts++;
            else supplements.put(api.id(),edge.id());
        }
        int omitted=0;
        for(var entry:supplements.entrySet()) {
            if (admitted.size()==8) omitted++;
            else admitted.put(entry.getKey(),entry.getValue());
        }
        return omitted;
    }

    void describe(Artifact api,Map<String,Object> row,String proof) {
        boolean direct=supplements.containsKey(api.id());
        row.put("provenance",direct?"direct_signature":"override");
        row.put(direct?"implementsEdge":"override",proof);
        var alternatives=new TreeMap<String,Map<String,Object>>();
        String port="java.interface:"+owner(api);
        boolean supported=api.equals(declaration(port,"java.interface")) && matches(api,"");
        for(var edge:memberships(port,false)) {
            if (edge.sourceId().equals("java.class:"+owner(selected))) continue;
            var method=supported && exact(edge)?declaration(edge.sourceId(),"java.class"):null;
            if (method==null || !matches(method,owner(api))) {
                skippedClasses++;
                continue;
            }
            int line=service.provider().methodLine(method,source(method));
            require(line>0);
            alternatives.put(method.id(),Map.of("id",method.id(),"path",method.sourceLocation(),
                    "line",line,"implementsEdge",edge.id()));
        }
        row.put("alternatives",alternatives.values().stream().limit(4).toList());
        row.put("omittedAlternatives",Math.max(0,alternatives.size()-4));
    }

    void hint(AgentCallers.Site site,Map<String,Object> row) {
        if (site.edge().targetId().equals(selected.id())) return;
        var port=view.artifact(site.edge().targetId());
        syntax.receiver(site.caller(),source(site.caller()),owner(port),port.name(),site.token().line(),
                site.token().column(),view::contains).filter(r->wiring.test(r.marker(),r.annotation()))
                .ifPresent(r->row.put("injection",Map.of("field",r.field(),"line",r.line(),"qualifier",r.qualifier())));
    }

    void counts(Map<String,Object> answer) {
        answer.put("explainDispatch",true);
        answer.put("skippedInterfaceCount",skippedPorts);
        answer.put("skippedImplementationCount",skippedClasses);
    }
}
