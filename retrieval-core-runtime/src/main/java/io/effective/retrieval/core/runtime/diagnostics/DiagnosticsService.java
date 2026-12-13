package io.effective.retrieval.core.runtime.diagnostics;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.Comparator;
import java.util.List;

public class DiagnosticsService {
    private final SchemaRegistry registry;

    public DiagnosticsService() {
        this(new SchemaRegistry());
    }

    public DiagnosticsService(SchemaRegistry registry) {
        this.registry = registry;
    }

    public Diagnostic normalize(Diagnostic diagnostic) {
        return registry.normalizeDiagnostic(diagnostic);
    }

    public List<Diagnostic> aggregate(List<Diagnostic> diagnostics, DiagnosticSeverity minimumSeverity) {
        int threshold = severityRank(minimumSeverity == null ? DiagnosticSeverity.INFO : minimumSeverity);
        return diagnostics.stream()
                .map(this::normalize)
                .filter(diagnostic -> severityRank(diagnostic.severity()) >= threshold)
                .distinct()
                .sorted(Comparator.comparing(Diagnostic::code).thenComparing(Diagnostic::message))
                .toList();
    }

    private int severityRank(DiagnosticSeverity severity) {
        return switch (severity) {
            case INFO -> 1;
            case WARN -> 2;
            case ERROR -> 3;
        };
    }
}
