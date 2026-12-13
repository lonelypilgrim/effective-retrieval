package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (T040, contracts/java-parse-settings.md "Backward compatibility"): the
 * {@link SymbolSolverActivation} precedence edges NOT covered by {@link LegacySymbolSolverSettingTest} —
 * a malformed LEGACY value flows its own java-source WARN (and resolves OFF); a malformed NEW-key
 * java-parse block does NOT emit a duplicate WARN here (the parse seam owns that); the new key wins even
 * when malformed legacy is present; and a null profile resolves OFF silently.
 */
class SymbolSolverActivationEdgeTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen");
    }

    @Test
    void nullProfileResolvesOffSilently() {
        assertThat(SymbolSolverActivation.resolve(null, diagnostics::add)).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedLegacyValueResolvesOffAndFlowsLegacyWarn() {
        // Legacy symbolSolver is a String, not a Boolean: the legacy reader emits its OWN malformed WARN
        // (java-source code) and defaults OFF. The new key is absent so the legacy result governs.
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of("java-source", Map.of("symbolSolver", "yes-please"))), diagnostics::add);

        assertThat(enabled).isFalse();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details())
                .containsEntry("key", "pluginSettings.java-source.symbolSolver");
    }

    @Test
    void malformedNewKeyDoesNotDoubleWarnHere() {
        // A malformed java-parse.enrichers.symbolSolver (unknown string) is surfaced ONCE by the parse
        // seam, NOT here: this resolver uses a no-op sink for the java-parse block. So with the new key
        // unrecognized (=> absent override) and no legacy key, it resolves OFF with NO diagnostic emitted.
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of("java-parse", Map.of("enrichers", Map.of("symbolSolver", "perhaps")))),
                diagnostics::add);

        assertThat(enabled).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void newKeyOnWinsEvenWhenLegacyValueIsMalformed() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of(
                        "java-source", Map.of("symbolSolver", "garbage"),
                        "java-parse", Map.of("enrichers", Map.of("symbolSolver", "on")))),
                diagnostics::add);

        // The canonical new key (on) wins; the malformed legacy value is never consulted, so no WARN.
        assertThat(enabled).isTrue();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void newKeyCaseInsensitiveOffWinsOverLegacyOn() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of(
                        "java-source", Map.of("symbolSolver", true),
                        "java-parse", Map.of("enrichers", Map.of("symbolSolver", "OFF")))),
                diagnostics::add);
        assertThat(enabled).isFalse();
    }
}
