package io.effective.retrieval.core.runtime.diagnostics;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticsServiceTest {
    @Test
    void aggregatesWithSeverityFilteringOrderingAndUnknownCodeNormalization() {
        DiagnosticsService service = new DiagnosticsService();
        Diagnostic warn = diagnostic("graph.stale_generation", DiagnosticSeverity.WARN);
        Diagnostic info = diagnostic("artifact.not_found", DiagnosticSeverity.INFO);
        Diagnostic unknown = diagnostic("plugin.weird", DiagnosticSeverity.ERROR);

        List<Diagnostic> diagnostics = service.aggregate(List.of(warn, info, warn, unknown), DiagnosticSeverity.WARN);

        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("graph.stale_generation", "plugin.unknown_diagnostic_code");
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, code, List.of(), null, List.of(), null, "generation-1", "test");
    }
}
