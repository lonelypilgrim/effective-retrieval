package io.effective.retrieval.mcp.trace;

import java.nio.file.Path;
import java.util.function.Function;

/**
 * Where the trace goes, and who turned it on (FR-011, FR-011a).
 *
 * <p>Resolved ONCE at process start and fixed for the process lifetime — the same
 * process-lifetime shape as {@code ER_MCP_TOOL_TIER}. Changing the variable in a running process
 * has no effect, because tracing state must not be a function of call order.
 *
 * <p><strong>Environment only.</strong> FR-011a originally called for a project-profile key as a
 * second source. Implementation found no honest home for it: {@code ProjectProfile} models
 * {@code pluginSettings} and nothing else that a server-level operator setting belongs in, and the
 * established process-lifetime precedent ({@code ER_MCP_TOOL_TIER}) is likewise environment-only.
 * Wiring it through the plugin namespace would be a category error; leaving
 * {@code resolve(env, profileDirectory)} in place unwired would be worse — an operator who set the
 * profile key would get a silently disabled session, no file and no diagnostic, which is precisely
 * the dishonesty this feature exists to oppose. The requirement is narrowed rather than faked; see
 * the spec's Out of Scope and ROADMAP #250.
 */
public record CallTraceConfig(Path directory, String enabledBy) {

    public static final String ENV_VAR = "ER_MCP_TRACE_DIR";
    public static final String ENABLED_BY_ENV = "env";

    /** A configuration that never traces. */
    public static CallTraceConfig disabled() {
        return new CallTraceConfig(null, null);
    }

    public boolean enabled() {
        return directory != null;
    }

    /**
     * Resolves from the environment. Absent, empty or blank means disabled, and disabled means no
     * directory is created and nothing is written.
     */
    public static CallTraceConfig fromEnvironment(Function<String, String> env) {
        String fromEnv = env == null ? null : env.apply(ENV_VAR);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return new CallTraceConfig(Path.of(fromEnv.trim()), ENABLED_BY_ENV);
        }
        return disabled();
    }
}
