package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.*;
import java.util.*;
import java.util.function.Function;

/** Explicit catalog selection and static schemas. Neither path performs model discovery. */
final class BehaviorRouter {
    static final String TOOL="search_code_by_behavior";
    private BehaviorRouter() {}
    static boolean install(McpToolGateway gateway,Function<String,String> env,AgentProject project,List<String> names,
                        AgentReferences refs,RetrievalRuntimeFactory factory) {
        boolean dedicated=names.contains(TOOL);
        boolean enabled=names.contains("open_source") && (dedicated || names.contains("er_lookup"))
                && env.apply("ER_BEHAVIOR_HOME")!=null;
        if(dedicated && !enabled) throw new IllegalArgumentException("Behavior search needs open_source and ER_BEHAVIOR_HOME");
        BehaviorSearch search=null;
        if(enabled) {
            var options=BehaviorCommand.options(env);
            var index=BehaviorIndex.configured(project,factory,options.home(),options.partial(),options.threshold());
            search=new BehaviorSearch(index,refs);
            if(dedicated) {
                String schema="mcp/agent/"+TOOL+".schema.json";
                var descriptor=new PluginToolDescriptor(TOOL,
                        "Describe desired Java behavior when the method name is unknown. Ranked leads only. Inspect sourceRef with open_source.",
                        schema,schema,32768,"SLOW",List.of(),List.of(),"SUPPORTED","");
                var selected=search;
                gateway.register(descriptor,args->AgentCatalog.wire(selected.search(args)));
            }
        }
        String lookup="mcp/agent/"+(enabled?"semantic_lookup":"er_lookup")+".schema.json";
        String description="Find a file or literal before indexing. Use symbol for indexed identity, description for ranked leads. Check source before citing. For an exact file or symbol use inline=true to include source. For file or symbol references use verification=file for a checked file only, otherwise strict.";
        if(enabled) description+=" Use semantic for behavior leads with open_source. Semantic limit 1–5.";
        var behavior=search;
        gateway.register(new PluginToolDescriptor("er_lookup",description,lookup,lookup,32768,"FAST",
                List.of(),List.of(),"SUPPORTED",""),args->{
            if(behavior==null || !"semantic".equals(args.get("mode"))) return AgentCatalog.wire(refs.lookup(args));
            var request=new HashMap<>(args);
            request.remove("mode");
            return AgentCatalog.wire(behavior.search(request));
        });
        return enabled;
    }
}
