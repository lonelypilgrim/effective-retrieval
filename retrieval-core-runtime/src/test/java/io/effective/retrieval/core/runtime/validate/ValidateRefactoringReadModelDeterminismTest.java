package io.effective.retrieval.core.runtime.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.validate.ValidateRefactoringFixtures.Builder;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T015 (TQ item 8, FR-016) — identical snapshot ⇒ byte-equal serialized {@link ValidationResult}
 * regardless of artifact/link insertion order.
 */
class ValidateRefactoringReadModelDeterminismTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Builder richGraph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .add("spring.bean:a", "spring.bean", "a", "ctx.xml")
                .add("spring.bean:b", "spring.bean", "b", "ctx.xml")
                .add("spring.bean:c", "spring.bean", "c", "ctx.xml")
                .add("java.method:org.x.X#m()", "java.method", "m", "X.java")
                .add("test.junit.method:org.x.SvcTest#t", "test.junit.method", "t", "SvcTest.java")
                .link("spring.bean:svc", "java.class:org.x.Svc", "configured_as", Confidence.EXACT)
                .link("spring.bean:a", "spring.bean:svc", "injects", Confidence.EXACT)
                .link("spring.bean:b", "spring.bean:svc", "injects", Confidence.EXACT)
                .link("spring.bean:c", "spring.bean:svc", "injects", Confidence.EXACT)
                .link("java.method:org.x.X#m()", "java.class:org.x.Svc", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#t", "java.class:org.x.Svc", "tests", Confidence.HEURISTIC);
    }

    private String serialize(io.effective.retrieval.core.api.model.GraphSnapshot g) throws Exception {
        return JSON.writeValueAsString(
                readModel.validate(g, "java.class:org.x.Svc", ChangeType.DELETE, null, null, null, true));
    }

    @Test
    void shuffledInsertionOrderProducesByteEqualResult() throws Exception {
        String baseline = serialize(richGraph().build());
        for (long seed : new long[] {1L, 7L, 42L, 1000L}) {
            assertThat(serialize(richGraph().buildShuffled(seed)))
                    .as("seed " + seed + " must match baseline byte-for-byte")
                    .isEqualTo(baseline);
        }
    }
}
