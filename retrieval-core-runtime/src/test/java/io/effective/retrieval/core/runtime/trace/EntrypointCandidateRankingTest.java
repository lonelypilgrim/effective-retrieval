package io.effective.retrieval.core.runtime.trace;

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
 * Feature 169 (T013, SC-002) — when a URL matches multiple endpoints, BOTH candidates are returned,
 * ranked literal-above-templated with exact specificityRank + reason; never a silent single winner.
 */
class EntrypointCandidateRankingTest {

    @TempDir
    Path projectRoot;

    @Test
    void usersListReturnsBothLiteralAndTemplatedRankedLiteralAbove() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMultiEndpoint());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/list", null,
                RetrievalControls.defaults(), null);

        List<EntrypointCandidate> candidates = result.candidates();
        assertThat(candidates).hasSize(2);
        // Literal first (rank 0), templated second (rank > 0). Never a silent single winner.
        assertThat(candidates.get(0).artifactId()).isEqualTo("spring.endpoint:literal");
        assertThat(candidates.get(0).specificityRank()).isEqualTo(0);
        assertThat(candidates.get(0).specificityReason())
                .isEqualTo("2 literal segment(s), 0 path-variable(s), 0 wildcard(s)");
        assertThat(candidates.get(1).artifactId()).isEqualTo("spring.endpoint:templated");
        assertThat(candidates.get(1).specificityRank()).isGreaterThan(0);
        assertThat(candidates.get(1).specificityReason())
                .isEqualTo("1 literal segment(s), 1 path-variable(s), 0 wildcard(s)");
    }

    @Test
    void equalSpecificityTieIsTieBrokenById() {
        // /orders matches both ordersGet and ordersPost — both literal /orders (equal specificity).
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMultiEndpoint());

        EntrypointTraceResult result = service.traceFromEntrypoint("/orders", null,
                RetrievalControls.defaults(), null);

        List<EntrypointCandidate> candidates = result.candidates();
        assertThat(candidates).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersGet", "spring.endpoint:ordersPost");
        assertThat(candidates.get(0).specificityRank()).isEqualTo(candidates.get(1).specificityRank());
    }
}
