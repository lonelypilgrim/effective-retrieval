package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 241 (T040, contracts/java-parse-settings.md "Backward compatibility"): the new canonical
 * {@code java-parse.enrichers.symbolSolver} key governs the symbol-solver lane. When it is ABSENT, the
 * legacy {@code java-source.symbolSolver} is honored silently (no superseded/precedence diagnostic).
 * When the new key is present it wins regardless of the legacy value.
 */
class LegacySymbolSolverSettingTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen");
    }

    @Test
    void neitherKeySetIsOffNoDiagnostic() {
        boolean enabled = SymbolSolverActivation.resolve(profile(Map.of()), diagnostics::add);
        assertThat(enabled).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void legacyKeyHonoredWhenNewKeyAbsentNoDiagnostic() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of("java-source", Map.of("symbolSolver", true))), diagnostics::add);
        assertThat(enabled).isTrue();
        // No superseded/precedence diagnostic — the legacy key is honored SILENTLY.
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void legacyKeyOffHonoredWhenNewKeyAbsent() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of("java-source", Map.of("symbolSolver", false))), diagnostics::add);
        assertThat(enabled).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void newKeyOnWinsOverLegacyOff() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of(
                        "java-source", Map.of("symbolSolver", false),
                        "java-parse", Map.of("enrichers", Map.of("symbolSolver", "on")))),
                diagnostics::add);
        assertThat(enabled).isTrue();
        // No superseded diagnostic emitted even when both keys are set.
        assertThat(diagnostics).noneSatisfy(d ->
                assertThat(d.code()).contains("superseded"));
    }

    @Test
    void newKeyOffWinsOverLegacyOn() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of(
                        "java-source", Map.of("symbolSolver", true),
                        "java-parse", Map.of("enrichers", Map.of("symbolSolver", "off")))),
                diagnostics::add);
        assertThat(enabled).isFalse();
    }

    @Test
    void newKeyOnAloneEnables() {
        boolean enabled = SymbolSolverActivation.resolve(
                profile(Map.of("java-parse", Map.of("enrichers", Map.of("symbolSolver", "on")))),
                diagnostics::add);
        assertThat(enabled).isTrue();
        assertThat(diagnostics).isEmpty();
    }
}
