package contract;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphScoring;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpBoundedResponseTest {
    @Test
    void controlsRejectInvalidBoundsAndGraphScoresAreRoundedAndClamped() {
        assertThatThrownBy(() -> new RetrievalControls(0.25, 0, 32768, 8, 8, 200, true, Set.of(), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(GraphScoring.score(1.0, 1.0, 1, false)).isEqualTo(1.0);
        assertThat(GraphScoring.score(0.55, 0.60, 5, true)).isEqualTo(0.4371);
    }
}
