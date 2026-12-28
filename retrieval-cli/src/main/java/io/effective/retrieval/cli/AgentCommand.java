package io.effective.retrieval.cli;

import io.effective.retrieval.mcp.AgentCatalog;
import java.io.PrintStream;
import io.effective.retrieval.core.runtime.service.*;

/** The enclosing CLI invocation owns and releases the facade. */
final class AgentCommand {
    private AgentCommand() {}

    static int execute(String command, String[] rest, RetrievalCliFacade facade, PrintStream out) {
        if ("agent-route".equals(command)) {
            var options=new java.util.ArrayList<>(java.util.List.of(rest));
            boolean roles=options.remove("--test-roles");
            boolean dispatch=options.remove("--explain-dispatch");
            rest=options.toArray(String[]::new);
            if (rest.length != 1 || rest[0].getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8192) {
                throw new IllegalArgumentException("Expected one bounded JSON object");
            }
            var input=AgentCatalog.arguments(rest);
            if (roles) {
                if (input.containsKey("testRoles")) throw new IllegalArgumentException("Duplicate testRoles");
                input.put("testRoles",true);
            }
            if (dispatch) {
                if (input.containsKey("explainDispatch")) throw new IllegalArgumentException("Duplicate explainDispatch");
                input.put("explainDispatch",true);
            }
            if (input.containsKey("witness") || input.containsKey("ranked") || input.containsKey("recoverFrom") || input.containsKey("explainDispatch") || input.containsKey("testRoles") || input.containsKey("serviceChange") || input.containsKey("indexedRoute") || input.containsKey("evidenceRole") || input.containsKey("known")) {
                var factory=facade.agentFactory();
                var project=AgentCatalog.session(System.getenv("EFFECTIVE_RETRIEVAL_ROOT"),
                        factory,java.util.List.of("find_callers"),facade::switchProject);
                var lookup=new AgentLookup(project,facade::resolveSymbol,(q,c)->facade.searchForAgent(q,null,null,c));
                var refs=new AgentReferences(lookup,factory::declarationLine,false,false,System::nanoTime);
                var answer=new AgentCallers(project,factory,refs).callers(input);
                CliJson.writeStrict(out,AgentCatalog.wire(answer));
                return answer.containsKey("error")?1:0;
            }
            var result = AgentRoute.compute(input);
            CliJson.writeStrict(out, result);
            return result.containsKey("error") ? 1 : 0;
        }
        var arguments = AgentCatalog.arguments(rest);
        var session = AgentCatalog.session(System.getenv("EFFECTIVE_RETRIEVAL_ROOT"),
                facade.agentFactory(), java.util.List.of("er_project"), facade::switchProject);
        boolean lookup = command.equals("agent-lookup");
        var answer = lookup ? new io.effective.retrieval.core.runtime.service.AgentLookup(session,
                facade::resolveSymbol,(q,c) -> facade.searchForAgent(q,null,null,c)).lookup(arguments)
                : session.project(arguments);
        CliJson.writeStrict(out, lookup ? AgentCatalog.wire(answer) : answer);
        return answer.containsKey("error") ? 1 : 0;
    }
}
