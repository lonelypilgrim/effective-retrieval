package io.effective.retrieval.core.api.model;

import io.effective.retrieval.core.api.contract.RetrievalError;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 129: verifies that {@link RetrievalError} carries all five required fields —
 * {@code code}, {@code message}, {@code hint}, {@code retryable}, and {@code details}.
 */
class RetrievalErrorTest {

    @Test
    void recordCarriesAllFiveFields() {
        RetrievalError error = new RetrievalError(
                "artifact.not_found", "No such artifact", "Run search_artifacts.", false, Map.of("key", "val"));

        assertThat(error.code()).isEqualTo("artifact.not_found");
        assertThat(error.message()).isEqualTo("No such artifact");
        assertThat(error.hint()).isEqualTo("Run search_artifacts.");
        assertThat(error.retryable()).isFalse();
        assertThat(error.details()).containsEntry("key", "val");
    }

    @Test
    void retryableTruePropagatesCorrectly() {
        RetrievalError error = new RetrievalError(
                "generation.not_indexed", "Project not indexed", "Index the project first.", true, null);

        assertThat(error.code()).isEqualTo("generation.not_indexed");
        assertThat(error.retryable()).isTrue();
        assertThat(error.hint()).isEqualTo("Index the project first.");
    }

    @Test
    void nullDetailsBecomeEmptyMap() {
        RetrievalError error = new RetrievalError("request.invalid_parameter", "Blank id", "Provide a non-blank id.", false, null);

        assertThat(error.details()).isNotNull().isEmpty();
    }

    @Test
    void nullHintIsPermitted() {
        // hint is nullable — callers may pass null when there is no actionable hint
        RetrievalError error = new RetrievalError("artifact.not_found", "Not found", null, false, Map.of());

        assertThat(error.hint()).isNull();
    }

    @Test
    void detailsMapIsImmutable() {
        java.util.Map<String, Object> mutable = new java.util.HashMap<>();
        mutable.put("a", 1);
        RetrievalError error = new RetrievalError("artifact.not_found", "msg", "hint", false, mutable);

        // Mutation of the original map must not affect the record
        mutable.put("b", 2);
        assertThat(error.details()).containsOnlyKeys("a");
    }
}
