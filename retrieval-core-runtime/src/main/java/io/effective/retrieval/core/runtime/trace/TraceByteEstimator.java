package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import java.util.List;

/**
 * Feature 169 — a deterministic STRUCTURAL byte estimate for a trace page (083 budgeting vocabulary).
 * Not the wire byte length; a stable per-item approximation so {@code pageInfo.byteEstimate} is
 * reproducible across runs.
 */
final class TraceByteEstimator {
    private static final int PER_HOP = 160;
    private static final int PER_CANDIDATE = 200;
    private static final int PER_SECTION_ROW = 220;

    private TraceByteEstimator() {
    }

    static int entrypointBytes(List<EntrypointCandidate> candidates, List<TraceHop> downstream,
                               List<TraceHop> tables, List<TraceHop> tests) {
        return candidates.size() * PER_CANDIDATE
                + downstream.size() * PER_HOP
                + tables.size() * PER_HOP
                + tests.size() * PER_HOP;
    }

    static int tableBytes(List<StatementReaderWriter> readers, List<EntityRepositoryMapper> mappers,
                          List<TraceHop> tests) {
        return readers.size() * PER_SECTION_ROW
                + mappers.size() * PER_SECTION_ROW
                + tests.size() * PER_HOP;
    }
}
