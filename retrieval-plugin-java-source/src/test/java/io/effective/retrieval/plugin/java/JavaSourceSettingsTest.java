package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 089 — {@link JavaSourceSettings} parsing: default-OFF, absent-key silence, malformed WARN. */
class JavaSourceSettingsTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen");
    }

    @Test
    void nullProfileIsDefaultOff() {
        JavaSourceSettings settings = JavaSourceSettings.from(null, diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(settings.resolveDependencyJars()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void emptyPluginSettingsIsDefaultOffNoDiagnostic() {
        JavaSourceSettings settings = JavaSourceSettings.from(profile(Map.of()), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void absentJavaSourceKeyIsDefaultOffNoDiagnostic() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("clustering", Map.of("enabled", true))), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void absentSymbolSolverKeyIsDefaultOffNoDiagnostic() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of())), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(settings.resolveDependencyJars()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void symbolSolverTrueEnablesLaneNoDiagnostic() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of("symbolSolver", true))), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isTrue();
        assertThat(settings.resolveDependencyJars()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void symbolSolverFalseIsOffNoDiagnostic() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of("symbolSolver", false))), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void resolveDependencyJarsTrueParses() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of("symbolSolver", true, "resolveDependencyJars", true))),
                diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isTrue();
        assertThat(settings.resolveDependencyJars()).isTrue();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void nonBooleanSymbolSolverIsOffPlusExactlyOneWarn() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of("symbolSolver", "yes"))), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.get(0);
        assertThat(d.code()).isEqualTo("java-source.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("java-source");
        assertThat(d.details()).containsEntry("key", "pluginSettings.java-source.symbolSolver");
        assertThat(d.details()).containsEntry("observedType", "String");
    }

    @Test
    void nonMapJavaSourceSubmapIsOffPlusExactlyOneWarn() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", "not-a-map")), diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isFalse();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).code()).isEqualTo("java-source.malformed_settings");
        assertThat(diagnostics.get(0).details()).containsEntry("key", "pluginSettings.java-source");
    }

    @Test
    void nonBooleanResolveDependencyJarsIsOffPlusOneWarn() {
        JavaSourceSettings settings = JavaSourceSettings.from(
                profile(Map.of("java-source", Map.of("symbolSolver", true, "resolveDependencyJars", 1))),
                diagnostics::add);
        assertThat(settings.symbolSolverEnabled()).isTrue();
        assertThat(settings.resolveDependencyJars()).isFalse();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key",
                "pluginSettings.java-source.resolveDependencyJars");
    }
}
