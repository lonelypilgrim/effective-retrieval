package io.effective.retrieval.mcp.trace;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-011, FR-011a): the enablement control.
 *
 * <p>Resolution is a pure function of an injected environment lookup, so these are real assertions
 * rather than process-environment mutation -- which feature 357 removed from this repository for
 * making {@code clean verify} nondeterministic under parallelism.
 */
class CallTraceConfigTest {

    private static java.util.function.Function<String, String> env(Map<String, String> values) {
        return values::get;
    }

    @Test
    void absentEnvironmentMeansDisabled() {
        CallTraceConfig config = CallTraceConfig.fromEnvironment(env(Map.of()));

        assertThat(config.enabled()).isFalse();
        assertThat(config.directory()).isNull();
        assertThat(config.enabledBy()).isNull();
    }

    @Test
    void anEmptyOrBlankEnvironmentValueMeansDisabled() {
        assertThat(CallTraceConfig.fromEnvironment(env(Map.of(CallTraceConfig.ENV_VAR, ""))).enabled())
                .isFalse();
        assertThat(CallTraceConfig.fromEnvironment(env(Map.of(CallTraceConfig.ENV_VAR, "   "))).enabled())
                .isFalse();
    }

    @Test
    void theEnvironmentEnablesTracingAndNamesItselfAsTheSource() {
        CallTraceConfig config =
                CallTraceConfig.fromEnvironment(env(Map.of(CallTraceConfig.ENV_VAR, "/tmp/er-traces")));

        assertThat(config.enabled()).isTrue();
        assertThat(config.directory()).isEqualTo(Path.of("/tmp/er-traces"));
        assertThat(config.enabledBy()).isEqualTo(CallTraceConfig.ENABLED_BY_ENV);
    }

    @Test
    void theEnvironmentIsTheOnlyEnablementSource() {
        // FR-011a was NARROWED during the diff gate: ProjectProfile models pluginSettings and
        // nothing a server-level operator setting belongs in, and the process-lifetime precedent
        // (ER_MCP_TOOL_TIER) is likewise environment-only. Leaving an unwired profile path would
        // have given an operator a silently disabled session -- no file, no diagnostic.
        assertThat(CallTraceConfig.fromEnvironment(env(Map.of())).enabled()).isFalse();
        assertThat(CallTraceConfig.fromEnvironment(env(Map.of(CallTraceConfig.ENV_VAR, "/tmp/x"))).enabled())
                .isTrue();
    }

    @Test
    void aLaterEnvironmentChangeCannotAffectAnAlreadyResolvedConfig() {
        // FR-011: read ONCE, fixed for the process lifetime. The resolved record is immutable, so a
        // mutated lookup cannot reach back into it.
        java.util.Map<String, String> mutable = new java.util.HashMap<>();
        mutable.put(CallTraceConfig.ENV_VAR, "/tmp/first");
        CallTraceConfig config = CallTraceConfig.fromEnvironment(mutable::get);

        mutable.put(CallTraceConfig.ENV_VAR, "/tmp/second");
        mutable.remove(CallTraceConfig.ENV_VAR);

        assertThat(config.directory()).isEqualTo(Path.of("/tmp/first"));
        assertThat(config.enabled()).isTrue();
    }

    @Test
    void surroundingWhitespaceIsTrimmedRatherThanCreatingAStrangeDirectory() {
        CallTraceConfig config =
                CallTraceConfig.fromEnvironment(env(Map.of(CallTraceConfig.ENV_VAR, "  /tmp/er  ")));

        assertThat(config.directory()).isEqualTo(Path.of("/tmp/er"));
    }

    @Test
    void theDisabledConfigIsInert() {
        assertThat(CallTraceConfig.disabled().enabled()).isFalse();
        assertThat(CallTraceConfig.disabled().directory()).isNull();
    }
}
