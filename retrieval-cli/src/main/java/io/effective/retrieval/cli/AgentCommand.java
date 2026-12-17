package io.effective.retrieval.cli;

import io.effective.retrieval.mcp.AgentCatalog;
import java.io.PrintStream;

/** The enclosing CLI invocation owns and releases the facade. */
final class AgentCommand {
    private AgentCommand() {}

    static int execute(String command, String[] rest, RetrievalCliFacade facade, PrintStream out) {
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
