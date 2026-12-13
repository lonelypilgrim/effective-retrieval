package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-g, FR-004) — a scheduling entrypoint whose {@code scheduling.runs} link is INFERRED and
 * reaches a {@code java.class} (the class-level fallback) yields a handler hop whose band is INFERRED
 * (carried verbatim, never upgraded) and is therefore advisory.
 */
class SchedulingClassFallbackTest {

    @TempDir
    Path projectRoot;

    @Test
    void inferredSchedulingRunsToClassYieldsInferredAdvisoryHandlerHop() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.schedulingClassFallback());

        EntrypointTraceResult result = service.traceFromEntrypoint("NightlyJob", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("scheduling.quartz_job:NightlyJob");
        TraceHop handler = result.candidates().get(0).handler();
        assertThat(handler).isNotNull();
        assertThat(handler.artifactId()).isEqualTo("java.class:NightlyJob");
        assertThat(handler.kind()).isEqualTo("java.class");
        // INFERRED carried verbatim from the producing link (never upgraded to EXACT) -> advisory.
        assertThat(handler.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(handler.advisory()).isTrue();
    }
}
