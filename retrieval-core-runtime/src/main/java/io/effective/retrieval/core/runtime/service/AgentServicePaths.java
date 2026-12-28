package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceReadModel;
import java.util.*;
import java.util.function.BiFunction;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;

/** One coherent publication. Branches are possible static paths, never bean selection. */
public record AgentServicePaths(AgentProject project,AgentReferences refs,AgentCallers callers,
        RetrievalRuntimeFactory factory,BiFunction<String,String,EntrypointTraceResult> boundary,
        java.util.function.Supplier<String> served) {
    EntrypointTraceResult checked(String generation,String route,String verb) {
        if (!generation.equals(served.get())) throw new IllegalArgumentException("generation");
        var result=boundary.apply(route,verb);
        if (!generation.equals(served.get())) throw new IllegalArgumentException("generation");
        return result;
    }
    static final Set<String> VERBS=Set.of("GET","POST","PUT","DELETE","PATCH");
    public Map<String,Object> trace(Map<String,Object> args) {
        if (!Collections.disjoint(args.keySet(),Set.of("id","name","path","line"))) {
            var selector=ServiceImpact.selector(args);
            if (selector==null) return invalid(args,true);
            return refs.graph(args,6144,(tree,pending)->{
                if (GenerationPublication.hasPredecessor(project.root(),tree.generation()))
                    return error("full_index_required","Use a clean full publication for service traces.");
                return new ServiceImpact().run(this,tree,args,selector,pending);
            });
        }
        if (!routeValid(args)) return invalid(args,false);
        String route=(String)args.get("route"),verb=(String)args.get("verb");
        boolean detailed=Boolean.TRUE.equals(args.get("evidencePaths"));
        boolean investigation=Boolean.TRUE.equals(args.get("investigation"));
        return refs.graph(args,32768,(tree,pending)->{
            if (GenerationPublication.hasPredecessor(project.root(),tree.generation()))
                return error("full_index_required","Use a clean full publication for service traces.");
            var reply=walk(tree,callers.view(tree),route,verb,detailed,investigation);
            return reply.finish(!reply.data.containsKey("endpoint")?"no_anchor":
                    reply.candidates.isEmpty()?"no_candidates":"candidates",args);
        });
    }

    private static boolean routeValid(Map<String,Object> args) {
        return !(!GraphEvidence.valid(args,false) || !Set.of("route","verb","evidencePaths","verification","compact","investigation").containsAll(args.keySet())
                || !(args.get("route") instanceof String route) || !route.matches("/[A-Za-z0-9_./{}-]{0,511}")
                || !(args.get("verb") instanceof String verb) || !VERBS.contains(verb)
                || !(args.getOrDefault("evidencePaths",false) instanceof Boolean detailed)
                || !(args.getOrDefault("compact",false) instanceof Boolean compact) || compact && detailed
                || !(args.getOrDefault("investigation",false) instanceof Boolean investigation)
                || investigation && (compact || detailed || !"strict".equals(args.getOrDefault("verification","strict"))));
    }

    private static Map<String,Object> invalid(Map<String,Object> args,boolean reverse) {
        var denied=error("invalid_request",reverse
                ?"Use only an exact method id or name, path and declaration line. Use strict verification."
                :"Pass the exact route template and uppercase verb. Choose at most one display option.");
        if (!"strict".equals(args.getOrDefault("verification","strict"))) return denied;
        var copy=new HashMap<>(args);
        var remove=new ArrayList<String>();
        int enabled=0;
        for (String flag:List.of("compact","investigation","evidencePaths")) {
            if (!copy.containsKey(flag)) continue;
            if (!(copy.remove(flag) instanceof Boolean value)) return denied;
            if (value) enabled++;
            remove.add(flag);
        }
        if (remove.isEmpty() || (reverse?ServiceImpact.selector(copy)==null:enabled<2 || !routeValid(copy)))
            return denied;
        return ServicePage.orderedFields(Map.of("status","error","error","invalid_request","remove",remove,
                "next","Remove the listed display options from your request and retry once with the same selector."));
    }

    ServicePage walk(ReferenceTree tree,IncomingEvidence.View graph,String route,String verb,boolean detailed,boolean investigation) {
        var reply=new ServicePage(route,verb,detailed,tree.generation(),investigation);
        var anchor=reply.anchor(checked(tree.generation(),route,verb),id->
                graph.contains(id) && EntrypointTraceReadModel.hasLiteralPattern(graph.artifact(id),route));
        if (anchor!=null) new ServiceWalk(tree,graph,factory,reply).start(anchor);
        return reply;
    }
}
