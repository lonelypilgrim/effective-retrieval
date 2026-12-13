package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationQueryTest {
    @Test
    void normalizesEntryIdCursorControlsAndAllowedArtifactKinds() {
        RetrievalControls controls = new RetrievalControls(0.55, 5, 2048, 4, 3, 20,
                false, Set.of("calls"), Set.of());

        FlowExplanationQuery query = new FlowExplanationQuery(
                " java.class:OrderController ",
                controls,
                Set.of(" java.class ", "db.table"),
                " cursor-1 ");

        assertThat(query.entryArtifactId()).isEqualTo("java.class:OrderController");
        assertThat(query.controls()).isSameAs(controls);
        assertThat(query.allowedArtifactKinds()).containsExactlyInAnyOrder("java.class", "db.table");
        assertThat(query.cursor()).isEqualTo("cursor-1");
    }

    @Test
    void defaultsControlsAndAllowsBlankEntryForStructuredDiagnostics() {
        FlowExplanationQuery query = new FlowExplanationQuery(" ", null, null, " ");

        assertThat(query.entryArtifactId()).isEqualTo("");
        assertThat(query.controls()).isEqualTo(RetrievalControls.defaults());
        assertThat(query.allowedArtifactKinds()).isEmpty();
        assertThat(query.cursor()).isNull();
    }
}
