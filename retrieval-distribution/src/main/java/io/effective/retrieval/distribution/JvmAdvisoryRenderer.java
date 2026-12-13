package io.effective.retrieval.distribution;

import io.effective.retrieval.distribution.JvmMemoryGate.Diagnostic;
import io.effective.retrieval.distribution.JvmMemoryGate.Report;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 368 (FR-003, FR-008) — a pure {@code Report -> lines} formatter. It never prints at its own
 * call site and it never CHOOSES a remedy: the report already carries the entry point and the literal
 * text, so this stays a formatter and the remedy stays assertable as structure.
 */
@FunctionalInterface
public interface JvmAdvisoryRenderer {

    List<String> render(Report report);

    static JvmAdvisoryRenderer standard() {
        return report -> {
            List<String> lines = new ArrayList<>();
            for (Diagnostic diagnostic : report.diagnostics()) {
                lines.add(diagnostic.remedy().isEmpty()
                        ? diagnostic.code() + ": " + diagnostic.message()
                        : diagnostic.code() + ": " + diagnostic.message()
                                + ". Remedy: " + diagnostic.remedy());
            }
            return List.copyOf(lines);
        };
    }
}
