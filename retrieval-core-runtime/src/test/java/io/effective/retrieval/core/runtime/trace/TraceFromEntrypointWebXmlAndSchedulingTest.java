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
 * Feature 169 (T017, ≥2 other idioms) — web.xml route path (web.mapping --routes_to--> web.servlet
 * --handled_by--> java.class, then class-level downstream) and the scheduling path (scheduling.runs
 * EXACT → java.method). Exact link-type + confidence assertions.
 */
class TraceFromEntrypointWebXmlAndSchedulingTest {

    @TempDir
    Path projectRoot;

    @Test
    void webXmlMappingRoutesThroughServletToHandlerClassThenDownstream() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.webXmlLegacy());

        EntrypointTraceResult result = service.traceFromEntrypoint("/legacy/report", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).hasSize(1);
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.artifactId()).isEqualTo("web.mapping:legacy");
        // The handler is reached via the web.servlet -> java.class chain; the terminal handler hop is the
        // java.class reached via web.handled_by EXACT.
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.class:LegacyServlet");
        assertThat(candidate.handler().linkType()).isEqualTo("web.handled_by");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        // Class-level downstream proceeds from the handler class.
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:LegacyServlet.service");
    }

    /**
     * Feature 207 (I-1 pin) — the entrypoint trace's covering-tests for a web.xml {@code java.class} servlet
     * handler must UNION the call-evidence tests of the handler class's DECLARED members (intended honesty
     * improvement; the trace has no no-member-fan-out contract). Pins that a test which {@code calls} the
     * class's member method surfaces as a covering test for the class handler. Were
     * {@code coveredByForClass} class-only, the class carries no inbound {@code tests} edge and this segment
     * would be empty — so this assertion fails under the reverted behavior.
     */
    @Test
    void webXmlClassHandlerCoveringTestsUnionMemberCallEvidence() {
        RetrievalService service =
                TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.webXmlClassHandlerMemberCovered());

        EntrypointTraceResult result = service.traceFromEntrypoint("/secured/report", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).hasSize(1);
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.class:SecuredServlet");
        assertThat(candidate.handler().linkType()).isEqualTo("web.handled_by");
        // The class handler's covering-tests UNION the member's call-evidence test (exact id).
        assertThat(result.tests()).extracting(TraceHop::artifactId)
                .containsExactly("test.junit.method:SecuredServletTest.servesReport");
    }

    @Test
    void schedulingJobResolvesScheduledMethodAndReachesHandlerViaSchedulingRuns() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.schedulingJob());

        EntrypointTraceResult result = service.traceFromEntrypoint("CleanupJob.run", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).hasSize(1);
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.artifactId()).isEqualTo("scheduling.scheduled_method:CleanupJob.run");
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:CleanupJob.run");
        assertThat(candidate.handler().linkType()).isEqualTo("scheduling.runs");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:CleanupJob.purge");
    }
}
