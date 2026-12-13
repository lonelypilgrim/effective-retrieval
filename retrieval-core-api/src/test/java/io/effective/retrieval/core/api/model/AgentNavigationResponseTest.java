package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentNavigationResponseTest {
    @Test
    void recordsBoundedPayloadSummaryFollowupHandlesAndContinuation() {
        ContinuationMetadata continuation = new ContinuationMetadata("cursor-1", 20,
                "search after java.class:Order", List.of("kind:java.class"), true, List.of());
        ResponseConfidence confidence = new ResponseConfidence(Confidence.EXACT, Confidence.HEURISTIC,
                java.util.Map.of("EXACT", 1, "HEURISTIC", 1));
        AgentNavigationResponse<String> response = new AgentNavigationResponse<>("gen-1",
                List.of("java.class:Order"), "1 result", List.of("java.class:Order"), true,
                512, continuation, List.of("TRUNCATED"), confidence);

        assertThat(response.fitsWithin(1024)).isTrue();
        assertThat(response.truncated()).isTrue();
        assertThat(response.continuation()).isEqualTo(continuation);
        assertThat(response.followupHandles()).containsExactly("java.class:Order");
        assertThat(response.responseConfidence()).isSameAs(confidence);
    }

    @Test
    void legacyConstructorDefaultsToNeutralResponseConfidence() {
        AgentNavigationResponse<String> response = new AgentNavigationResponse<>("gen-1",
                List.of(), "0 result(s)", List.of(), false, 128, null, List.of());

        assertThat(response.responseConfidence().highest()).isNull();
        assertThat(response.responseConfidence().lowest()).isNull();
        assertThat(response.responseConfidence().countsByBand()).isEmpty();
        assertThat(response.refinementHints()).isEmpty();
    }

    @Test
    void storesImmutableRefinementHints() {
        RefinementHint hint = new RefinementHint(SearchDiagnosticCodes.TOO_MANY_RESULTS,
                java.util.Map.of("cursor", "next"), "Continue with the returned cursor");

        AgentNavigationResponse<String> response = new AgentNavigationResponse<>("gen-1",
                List.of("java.class:Order"), "1 result", List.of("java.class:Order"), false,
                128, null, List.of(), ResponseConfidence.neutral(), List.of(hint));

        assertThat(response.refinementHints()).containsExactly(hint);
        assertThatThrownBy(() -> response.refinementHints().add(hint))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsTruncationWithoutContinuation() {
        assertThatThrownBy(() -> new AgentNavigationResponse<>("gen-1", List.of("a"), "summary",
                List.of("a"), true, 10, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("continuation");
    }
}
