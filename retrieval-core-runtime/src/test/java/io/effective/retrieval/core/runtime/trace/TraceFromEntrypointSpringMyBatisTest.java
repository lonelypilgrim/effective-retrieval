package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T016, integration) — the full Spring+MyBatis path: exactly one candidate; handler reached
 * via spring.endpoint.handled_by EXACT; bounded calls* chain to the mapper method (exact hop count +
 * ordered); method-level covering tests non-empty; every hop carries producer + project-root-relative
 * source + confidence; tables present-and-empty. Count assertions per the quickstart Count matrix.
 */
class TraceFromEntrypointSpringMyBatisTest {

    @TempDir
    Path projectRoot;

    @Test
    void fullEntrypointPathOnSpringMyBatisFixture() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null,
                RetrievalControls.defaults(), null);

        // Exactly one candidate, handler EXACT via spring.endpoint.handled_by.
        assertThat(result.candidates()).hasSize(1);
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.artifactId()).isEqualTo("spring.endpoint:UsersController.get");
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:UsersController.get");
        assertThat(candidate.handler().linkType()).isEqualTo("spring.endpoint.handled_by");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(candidate.unresolvedReason()).isNull();

        // Bounded calls* chain: handler -> UserService.find -> UserMapper.selectById, ordered.
        List<String> downstream = result.downstreamCalls().stream().map(TraceHop::artifactId).toList();
        // Ordered by (hopDistance, artifactId): find is distance 1, selectById is distance 2.
        assertThat(downstream).containsExactly(
                "java.method:UserService.find", "java.method:UserMapper.selectById");

        // Method-level covering tests for the handler java.method (non-empty here).
        assertThat(result.tests()).extracting(TraceHop::artifactId)
                .contains("test.junit.method:UsersControllerTest.getReturnsUser");

        // Every hop carries producer + project-root-relative source + confidence.
        assertThat(candidate.handler().producer()).isEqualTo("spring-mvc");
        assertThat(candidate.handler().sourcePath()).startsWith("src/");
        assertThat(result.downstreamCalls()).allSatisfy(hop -> {
            assertThat(hop.producer()).isNotBlank();
            assertThat(hop.sourcePath()).startsWith("src/");
            assertThat(hop.confidence()).isNotNull();
        });

        // Tables present-and-empty (cross-checks T015).
        assertThat(result.tables()).isEmpty();
    }
}
