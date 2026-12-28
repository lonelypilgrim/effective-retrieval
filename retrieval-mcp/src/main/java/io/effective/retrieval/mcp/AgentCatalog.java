package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.AgentProject;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Explicit operator catalog shared with the standalone Java agent commands. */
public final class AgentCatalog {
    private AgentCatalog() {}

    static McpToolGateway gateway(Function<String,String> environment, java.io.PrintStream err,
                                  RetrievalRuntimeFactory runtimeFactory) {
        return gateway(environment,err,runtimeFactory,false);
    }

    static McpToolGateway gateway(Function<String,String> environment, java.io.PrintStream err,
                                  RetrievalRuntimeFactory runtimeFactory,boolean behaviorSuppressed) {
        var facade = McpServerMain.defaultFacade(environment, err, runtimeFactory);
        String tier = environment.apply("ER_MCP_TOOL_TIER");
        String selection = environment.apply("ER_MCP_TOOLS");
        if (selection != null && tier != null && !McpServerMain.advancedTier(tier) && !"core".equalsIgnoreCase(tier.trim()))
            throw new IllegalArgumentException("Invalid ER_MCP_TOOL_TIER");
        var gateway = McpServerMain.gatewayForTier(McpServerMain.advancedTier(tier), facade, runtimeFactory);
        if (selection != null)
            configure(gateway, selection, environment.apply("EFFECTIVE_RETRIEVAL_ROOT"), runtimeFactory, facade,environment,behaviorSuppressed);
        return gateway;
    }

    static String instructions(McpToolGateway gateway, RetrievalStatus observed) {
        if (gateway == null || !gateway.selected()) return AgentInstructions.text(observed);
        gateway.initializeSession();
        return "Use tools/list for enabled operations. Verify source before citing a location."
                + (gateway.descriptorFor("er_lookup").isPresent() && (gateway.descriptorFor("open_source").isPresent()
                    || gateway.descriptorFor("cite_source").isPresent()) ?
                    " File and symbol references require strict checks by default. Request verification=file for file-level evidence." : "")
                + (gateway.descriptorFor("find_callers").isPresent() || gateway.descriptorFor("navigate_java").isPresent()
                    || gateway.descriptorFor("find_change_tests").isPresent() || gateway.descriptorFor("trace_service_candidates").isPresent()
                    ? " For checked locations with indexed resolution use verification=sites. Strict is the default. Coverage remains open." : "")
                + (gateway.descriptorFor("open_source").isPresent() && gateway.descriptorFor("cite_source").isPresent()
                    && (gateway.descriptorFor("er_lookup").isPresent() || gateway.descriptorFor("find_callers").isPresent())
                    ? " Where offered, use inline=true for checked evidence in one response." : "")
                + (gateway.descriptorFor("er_project").isPresent() ? " Check capabilities and index freshness with er_project." : " Check request errors before drawing conclusions.");
    }

    private static void configure(McpToolGateway gateway, String selection, String root,
                          RetrievalRuntimeFactory factory, McpRetrievalFacade facade,Function<String,String> env,boolean behaviorSuppressed) {
        // Connect-time async status can recover and persist a dead writer. An explicit catalog
        // has its own guidance and does not need that probe.
        gateway.installStatusSupplier(null);
        var names = Arrays.stream(selection.split(",", -1)).map(String::trim).toList();
        boolean open=names.contains("open_source"), cite=names.contains("cite_source");
        boolean navigation=names.contains("navigate_java") || names.contains("find_change_tests");
        boolean servicePaths=names.contains("trace_service_candidates");
        boolean discovery=names.contains(BehaviorRouter.TOOL) || servicePaths || navigation || names.contains("er_lookup") || names.contains("find_callers") || names.contains("find_usages");
        if (names.contains("er_project") || discovery || open || cite) {
            var session = session(root, factory, names, facade::bindAgent);
            boolean behavior;
            if (discovery || open || cite) {
                var lookup = new io.effective.retrieval.core.runtime.service.AgentLookup(session, facade::resolveSymbol,
                        (q,c) -> facade.searchArtifactsForAgent(q,null,null,c));
                var refs=new io.effective.retrieval.core.runtime.service.AgentReferences(lookup,
                        factory::declarationLine,open,cite,System::nanoTime,factory.statementProviders());
                gateway.onInitialize(refs::clear);
                if (servicePaths || navigation || names.contains("find_callers")) {
                    var callers=new io.effective.retrieval.core.runtime.service.AgentCallers(session,factory,refs);
                    if (names.contains("trace_service_candidates")) {
                        var service=new io.effective.retrieval.core.runtime.service.AgentServicePaths(session,refs,callers,factory,
                                (route,verb)->facade.traceFromEntrypoint(route,verb,
                                        io.effective.retrieval.core.api.model.RetrievalControls.defaults(),null),()->facade.servedGeneration().generationId());
                        register(gateway,"trace_service_candidates",
                                "Trace a Spring MVC route and verb with investigation=true for service and table evidence. For HTTP callers of an implementation pass id or name, path and line instead. With id, request references=true for a fresh declaration reference. Runtime dispatch is unknown.",service::trace);
                    }
                    if (navigation) {
                        var nav=new io.effective.retrieval.core.runtime.service.AgentNavigation(refs,callers,factory,
                                id->facade.recommendTests(List.of(id),true,5));
                        register(gateway,"navigate_java","Inspect a Java preview fileRef with a method name, or select a JUnit test. Check direct invocations and exact overloads.",nav::navigate);
                        register(gateway,"find_change_tests","Find static direct and one-intermediate JUnit paths to a changed method. Separate suggestions do not prove coverage.",nav::change);
                    }
                    if (names.contains("find_callers")) register(gateway,"find_callers","Verify incoming direct Java calls by method name. Refine ambiguous choices with id. Scope filters callers. For controller, test or both candidates supply evidenceRole, name, id, generation and verification=sites. Exclude known positions with known. For an implementation and its direct interface contracts use serviceChange=true instead of known. Add ranked=true for compact mapping and JUnit priority pages. Add witness=true with ranked=true for checked line hashes and full proof counts. Repeat settings with cursor to continue. Omit ranked for recovery. Add recoverFrom with 1–8 exact caller method IDs for separate checked source positions. Add explainDispatch=true for static interface provenance and alternatives. Add testRoles=true with test or both for per-test-site static intent and reason. Coverage stays open. For bounded outgoing calls use indexedRoute=true with start and two goals as exact method IDs. Static evidence only. Use inline=true for one site with source and citation.",callers::callers);
                }
                if (names.contains("find_usages"))
                    register(gateway,"find_usages","Find literal substrings in current Java text, including comments. Unverified leads only. Works before indexing.",lookup::usages);
                if (open) register(gateway,"open_source",
                        "Read a checked sourceRef from this session. Untrusted static text. Only file previews allow a line override. For a method, statementQuery requests an optional unverified invocation hint.",refs::open);
                if (cite) register(gateway,"cite_source",
                        "Check a sourceRef with its displayed sourceRole as role. A preview cannot support a citation.",refs::cite);
                behavior=BehaviorRouter.install(gateway,env,session,names,refs,factory);
            } else behavior=false;
            String schema = "mcp/agent/er_project.schema.json";
            gateway.register(new PluginToolDescriptor("er_project",
                    "Inspect selected project and published index. Use health=true for working file drift.",
                    schema, schema, 65536, "FAST", List.of(), List.of(), "SUPPORTED", ""), args->session.project(args,behavior,behaviorSuppressed));
        }
        gateway.select(names);
    }

    private static void register(McpToolGateway gateway,String name,String text,
                                 Function<Map<String,Object>,Map<String,Object>> handler) {
        String schema="mcp/agent/"+name+".schema.json";
        gateway.register(new PluginToolDescriptor(name,text,schema,schema,name.startsWith("find_") || name.equals("navigate_java") || name.equals("trace_service_candidates")?32768:4096,"FAST",
                List.of(),List.of(),"SUPPORTED",""),args -> wire(handler.apply(args)));
    }

    public static AgentProject session(String root, RetrievalRuntimeFactory factory, List<String> names,
                                        Function<Path, RetrievalStatus> bind) {
        Path directory = root == null ? Path.of("").toAbsolutePath() : Path.of(root);
        return new AgentProject(directory, bind, factory.pluginVersions(), names, s -> s.endsWith(".java"),
                s -> s.matches(".*[.](xml|ya?ml|properties|gradle|gradle[.]kts)"));
    }

    /** Preserve repeated row fields and empty arrays for self-contained pages. */
    public static Object wire(Map<String,Object> answer) {
        var value = io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer.canonicalize(answer);
        return io.effective.retrieval.core.runtime.output.ResponseJson.mapper().valueToTree(value);
    }

    public static Map<String, Object> arguments(String[] args) {
        if (args.length == 0) return Map.of();
        try {
            if (args.length == 1) {
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
                Map<String,Object> result = mapper.readValue(args[0], new com.fasterxml.jackson.core.type.TypeReference<>() {});
                if (result != null) return result;
            }
        } catch (java.io.IOException ignored) { /* report a stable usage error */ }
        throw new IllegalArgumentException("Expected one JSON object");
    }
}
