package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import org.junit.jupiter.api.Test;

/** Feature 216 (RC3): ServiceLoader discovery defaults to Noop when no executor is on the classpath. */
class ReviewExecutorRegistryTest {

    @Test
    void defaultsToNoopWhenNoExecutorIsRegistered() {
        // The retrieval-review-llm module is NOT on core-runtime's test classpath → no impl discovered.
        ReviewExecutor executor = ReviewExecutorRegistry.fromServiceLoader();
        assertThat(executor).isInstanceOf(NoopReviewExecutor.class);
        assertThat(executor.id()).isEqualTo("noop");
        assertThat(executor.execute(null, null, null)).isNull();
    }
}
