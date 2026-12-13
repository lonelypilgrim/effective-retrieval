package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Map;

/** Feature 169 — stable-coded structured diagnostics for the two trace capabilities (RC-003). */
final class TraceDiagnostics {
    static final String PRODUCER = "core-runtime";

    private TraceDiagnostics() {
    }

    static Diagnostic of(String code, DiagnosticSeverity severity, String message, String generationId,
                         List<String> affected, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, affected == null ? List.of() : affected, null,
                List.of(), recommendation(code), normalize(generationId), PRODUCER,
                details == null ? Map.of() : details);
    }

    static Diagnostic info(String code, String message, String generationId) {
        return of(code, DiagnosticSeverity.INFO, message, generationId, List.of(), Map.of());
    }

    static Diagnostic warn(String code, String message, String generationId) {
        return of(code, DiagnosticSeverity.WARN, message, generationId, List.of(), Map.of());
    }

    private static String recommendation(String code) {
        if (code.startsWith("entrypoint.no_persistence_hop")) {
            return "Use trace_from_table for the table direction.";
        }
        if (code.equals("entrypoint.ambiguous_handler")) {
            // Feature 261 (FR-007/FR-008): the named overloaded handlers; the primary pick is arbitrary.
            return "The declared handler name is ambiguous (overloaded); inspect the named candidate "
                    + "java.method ids and disambiguate the route or the handler signature if the wrong "
                    + "overload was expanded.";
        }
        if (code.equals("table.secondary_associations_omitted")) {
            // Feature 447 (GPH-16): the omitted associations are one reverse hop from each affected id.
            // Both associations point AT the affected id, so the walk must run against the default
            // direction of either tool (traverse: forward, query_graph: outgoing) -- diff-gate fold.
            return "List every association by walking INTO each affected statement/entity id: traverse "
                    + "with direction=reverse and linkTypeFilter=[class.implements_statement] or "
                    + "[repository_for_entity], or query_graph with direction=incoming and the same edgeTypes.";
        }
        return "Inspect the trace request, controls, index freshness, or graph snapshot.";
    }

    private static String normalize(String generationId) {
        return generationId == null || generationId.isBlank() ? "not-indexed" : generationId;
    }
}
