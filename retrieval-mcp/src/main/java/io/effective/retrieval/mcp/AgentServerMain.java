package io.effective.retrieval.mcp;

import java.io.*;
import java.nio.file.*;
import java.util.function.Function;

/** Single-project stdio launcher. All selection and request handling stays in the MCP gateway. */
public final class AgentServerMain {
    private static final String DEFAULTS = "er_lookup,find_callers,find_usages,open_source,cite_source,"
            + "er_project,navigate_java,find_change_tests,trace_service_candidates";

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
        String implicit = home == null ? DEFAULTS : DEFAULTS + "," + BehaviorRouter.TOOL;
        return McpServerMain.defaultGateway(key -> "ER_MCP_TOOLS".equals(key) && requested == null
                ? implicit : env.apply(key), err);
    }
}
