package io.effective.retrieval.core.runtime.trace;

import java.util.List;

/**
 * Feature 169 — the composed {@code trace_from_entrypoint} read-model (data-model.md Capability 1).
 * Segment order for the cursor: {@code candidates → downstreamCalls → tables → tests}.
 *
 * @param envelope        the shared bounded/resumable container
 * @param candidates      ALL matching entrypoint candidates, ordered by (specificityRank, artifactId)
 * @param downstreamCalls bounded forward {@code calls}* hops from the handler, ordered by (distance, id)
 * @param tables          db.table hops harvested from the forward walk; HONEST-EMPTY in v1 (MyBatis)
 * @param tests           method-level covering tests for the handler java.method
 */
public record EntrypointTraceResult(
        TraceResponseEnvelope envelope,
        List<EntrypointCandidate> candidates,
        List<TraceHop> downstreamCalls,
        List<TraceHop> tables,
        List<TraceHop> tests
) {
    public EntrypointTraceResult {
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
        downstreamCalls = List.copyOf(downstreamCalls == null ? List.of() : downstreamCalls);
        tables = List.copyOf(tables == null ? List.of() : tables);
        tests = List.copyOf(tests == null ? List.of() : tests);
    }

    /**
     * One resolved entrypoint candidate (data-model.md). {@code handler} is null when resolved-but-unhandled
     * (FR-008); {@code httpMethods} empty means "all verbs".
     */
    public record EntrypointCandidate(
            String artifactId,
            String kind,
            String matchedString,
            int specificityRank,
            String specificityReason,
            List<String> httpMethods,
            TraceHop handler,
            String unresolvedReason
    ) {
        public EntrypointCandidate {
            httpMethods = List.copyOf(httpMethods == null ? List.of() : httpMethods);
        }
    }
}
