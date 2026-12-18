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
    public Map<String,Object> trace(Map<String,Object> args) {
        if (!GraphEvidence.valid(args,false) || !Set.of("route","verb","evidencePaths","verification","compact").containsAll(args.keySet())
                || !(args.get("route") instanceof String route) || !route.matches("/[A-Za-z0-9_./{}-]{0,511}")
                || !(args.get("verb") instanceof String verb) || !Set.of("GET","POST","PUT","DELETE","PATCH").contains(verb)
                || !(args.getOrDefault("evidencePaths",false) instanceof Boolean detailed)
                || !(args.getOrDefault("compact",false) instanceof Boolean compact) || compact && detailed)
            return error("invalid_request","Pass a route template and uppercase HTTP verb.");
        return refs.graph(args,32768,(tree,pending)->{
            if (GenerationPublication.hasPredecessor(project.root(),tree.generation()))
                return error("full_index_required","Use a clean full publication for service traces.");
            var reply=new ServicePage(route,verb,detailed,tree.generation());
            var anchor=reply.anchor(checked(tree.generation(),route,verb),id->{
                var graph=callers.view(tree);
                return graph.contains(id) && EntrypointTraceReadModel.hasLiteralPattern(graph.artifact(id),route);
            });
            if (anchor==null) return reply.finish("no_anchor",args);
            var walk=new ServiceWalk(tree,callers.view(tree),factory,reply);
            walk.start(anchor);
            return reply.finish(reply.candidates.isEmpty()?"no_candidates":"candidates",args);
        });
    }
}
