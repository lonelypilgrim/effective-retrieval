package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T028, FR-014, TQ-004) — the table trace tests tail is BEST-EFFORT and HONEST-EMPTY for
 * java.interface mappers, springdata.repository, and jpa.entity subjects ({@code getTestCoverage}
 * default→empty). Honest emptiness is the behavior under test; the AC MUST NOT assert non-empty tests for
 * those subjects.
 */
class TableTraceTestsTailTest {

    @TempDir
    Path projectRoot;

    @Test
    void interfaceMapperSubjectYieldsHonestEmptyCoverage() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.myBatisOnly());
        TableTraceResult result = service.traceFromTable("users", RetrievalControls.defaults(), null);

        // The mapper TYPE is a java.interface -> getTestCoverage returns honest-empty coverage.
        assertThat(result.tests()).isEmpty();
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("table.no_covering_tests");
    }

    @Test
    void jpaEntityAndRepositorySubjectsYieldHonestEmptyCoverage() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.jpaOnly());
        TableTraceResult result = service.traceFromTable("patient", RetrievalControls.defaults(), null);

        // jpa.entity + springdata.repository (a java.interface) both yield honest-empty coverage.
        assertThat(result.tests()).isEmpty();
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("table.no_covering_tests");
        // The mapper RESULTS themselves are still present (the primary asserted value).
        assertThat(result.entityRepositoryMappers()).isNotEmpty();
    }
}
