package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 — the structural byte estimator is deterministic and monotonic in item counts, so
 * {@code pageInfo.byteEstimate} is reproducible (083 budgeting).
 */
class TraceByteEstimatorTest {

    private static TraceHop hop() {
        return new TraceHop("java.method:X.y", "java.method", "calls", "p", "src/X.java", 1, null, "r",
                Confidence.EXACT);
    }

    @Test
    void entrypointEstimateIsDeterministicAndGrowsWithItemCounts() {
        int empty = TraceByteEstimator.entrypointBytes(List.of(), List.of(), List.of(), List.of());
        EntrypointCandidate c = new EntrypointCandidate("spring.endpoint:E", "spring.endpoint", "/x", 0,
                "r", List.of(), hop(), null);
        int withItems = TraceByteEstimator.entrypointBytes(List.of(c), List.of(hop()), List.of(), List.of());
        assertThat(empty).isZero();
        assertThat(withItems).isGreaterThan(empty);
        // Deterministic: same inputs -> same estimate.
        assertThat(TraceByteEstimator.entrypointBytes(List.of(c), List.of(hop()), List.of(), List.of()))
                .isEqualTo(withItems);
    }

    @Test
    void tableEstimateGrowsWithBothSections() {
        StatementReaderWriter reader = new StatementReaderWriter(hop(), Access.READ, hop());
        EntityRepositoryMapper mapper = new EntityRepositoryMapper(hop(), null);
        int onlyReaders = TraceByteEstimator.tableBytes(List.of(reader), List.of(), List.of());
        int both = TraceByteEstimator.tableBytes(List.of(reader), List.of(mapper), List.of(hop()));
        assertThat(both).isGreaterThan(onlyReaders);
    }
}
