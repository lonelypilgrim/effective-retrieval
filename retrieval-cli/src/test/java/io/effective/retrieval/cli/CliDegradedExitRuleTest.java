package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 533 (FR-001, FR-002, FR-006): the producing commands' one exit rule, over every freshness value the
 * index-state surfaces name, not only the ones a real run reaches. The run-level matrix (`DegradedExitTest`)
 * cannot pin STALE, INCOMPATIBLE or NOT_INDEXED, because no producing command publishes them, so a rule that
 * also failed STALE would pass it (sabotage 2, evidence/sabotage.md).
 */
class CliDegradedExitRuleTest {

    @ParameterizedTest(name = "{0}: {1} without --degraded-ok, {2} with it")
    @CsvSource({
            "FRESH, 0, 0",
            "STALE, 0, 0",
            "INCOMPATIBLE, 0, 0",
            "NOT_INDEXED, 0, 0",
            "REUSED, 0, 0",
            "PARTIAL, 3, 0",
            "INVALID, 3, 0",
            "FAILED, 1, 1",
            "failed, 1, 1",
    })
    void onlyADegradedGenerationExitsThreeAndOnlyFailedExitsOne(String freshness, int plain, int accepted) {
        RetrievalStatus status = new RetrievalStatus(null, null, freshness, List.of());

        assertThat(JavaRetrievalCli.exitFor(status, false)).isEqualTo(plain);
        assertThat(JavaRetrievalCli.exitFor(status, true)).isEqualTo(accepted);
    }

    @ParameterizedTest
    @CsvSource({"PARTIAL", "INVALID"})
    void theDegradedExitIsTheDocumentedThree(String freshness) {
        assertThat(JavaRetrievalCli.exitFor(new RetrievalStatus(null, null, freshness, List.of()), false))
                .isEqualTo(JavaRetrievalCli.DEGRADED).isEqualTo(3);
    }
}
