package io.effective.retrieval.javaparse.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import org.junit.jupiter.api.Test;

/**
 * Feature 242 (FR-010, D1): {@link CallTargetFacts} mirrors the 241 enricher confidence cap — no call edge
 * is {@code EXACT}; the record rejects {@code EXACT}/{@code MANUAL} and defaults a null descriptor to "".
 */
class CallTargetFactsTest {

    private static EnricherProvenance prov() {
        return EnricherProvenance.bytecode("/out/X.class", false);
    }

    @Test
    void rejectsExactConfidence() {
        assertThatThrownBy(() -> new CallTargetFacts("com.ex.T", "()V", prov(), Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsManualConfidence() {
        assertThatThrownBy(() -> new CallTargetFacts("com.ex.T", "()V", prov(), Confidence.MANUAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsInferredAndHeuristic() {
        assertThat(new CallTargetFacts("com.ex.T", "()V", prov(), Confidence.INFERRED).confidence())
                .isEqualTo(Confidence.INFERRED);
        assertThat(new CallTargetFacts("com.ex.T", "()V", prov(), Confidence.HEURISTIC).confidence())
                .isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void nullDescriptorDefaultsToEmpty() {
        assertThat(new CallTargetFacts("com.ex.T", null, prov(), Confidence.INFERRED).descriptor()).isEmpty();
    }
}
