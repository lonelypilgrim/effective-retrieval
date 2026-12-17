package io.effective.retrieval.mcp;

import java.io.*;
import io.effective.retrieval.core.runtime.service.AgentCapabilities;
import io.effective.retrieval.core.runtime.service.BehaviorCommand;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.*;
import java.util.function.Function;

/** Single-project stdio launcher. All selection and request handling stays in the MCP gateway. */
public final class AgentServerMain {
    private AgentServerMain() {}

    public static void main(String[] args) {
        System.exit(run(args, System::getenv, System.in, System.out, System.err));
    }

    static int run(String[] args, Function<String,String> env, InputStream in, OutputStream out, PrintStream err) {
        McpToolGateway gateway;
        try {
            if (args.length != 0) throw new IllegalArgumentException();
            gateway = gateway(env, err);
        } catch (IOException | IllegalArgumentException e) {
            err.println("Invalid agent launch. Check arguments, project root, MCP tool selection and behavior options.");
            return 2;
        }
        return McpServerMain.serve(in, out, err, gateway);
    }

    static McpToolGateway gateway(Function<String,String> env, PrintStream err) throws IOException {
        String root = env.apply("EFFECTIVE_RETRIEVAL_ROOT");
        if (root == null || env.apply("ER_MCP_TIER") != null) throw new IllegalArgumentException();
        Path project = Path.of(root);
        if (!project.equals(project.toRealPath()) || !Files.isDirectory(project)) throw new IllegalArgumentException();
        String home = env.apply("ER_BEHAVIOR_HOME");
        if (home != null) {
            Path store = Path.of(home);
            if (!store.isAbsolute() || !store.normalize().equals(store)) throw new IllegalArgumentException();
        }
        String requested = env.apply("ER_MCP_TOOLS");
        if (requested != null) return McpServerMain.defaultGateway(env,err);
        if (home != null) BehaviorCommand.options(env);
        var capabilities=AgentCapabilities.probe(project);
        String implicit=String.join(",",capabilities.defaults(home!=null));
        return AgentCatalog.gateway(key -> switch(key) {
            case "ER_MCP_TOOLS" -> implicit;
            case "ER_BEHAVIOR_HOME" -> capabilities.strict() ? home : null;
            default -> env.apply(key);
        },err,RetrievalRuntimeFactory.localDefault(),home!=null && !capabilities.strict());
    }
}
