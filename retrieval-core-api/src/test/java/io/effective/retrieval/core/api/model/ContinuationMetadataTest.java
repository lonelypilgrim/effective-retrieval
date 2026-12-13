package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContinuationMetadataTest {
    @Test
    void supportsCursorScopedContinuationHints() {
        ContinuationMetadata metadata = new ContinuationMetadata("opaque:gen-1:hash", 40, null,
                List.of("raise min_score", "filter kind"), true, List.of());

        assertThat(metadata.cursor()).isEqualTo("opaque:gen-1:hash");
        assertThat(metadata.offset()).isEqualTo(40);
        assertThat(metadata.narrowingHints()).containsExactly("raise min_score", "filter kind");
        assertThat(metadata.hasMore()).isTrue();
    }

    @Test
    void rejectsHasMoreWithoutResumeHandle() {
        assertThatThrownBy(() -> new ContinuationMetadata(null, 0, null, List.of(), true, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hasMore");
    }
}
