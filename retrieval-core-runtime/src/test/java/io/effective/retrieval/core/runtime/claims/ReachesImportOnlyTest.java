package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.reaches;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (T032, W4): {@code reaches} with no {@code edgeTypes} does not cross an import-only link; naming
 * the link type in {@code edgeTypes} does.
 */
class ReachesImportOnlyTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();
    private final GraphSnapshot snapshot = ImportOnlyWalkFixture.snapshot();

    @Test
    void anUnscopedReachesDoesNotCrossAnUnusedImport() {
        assertThat(evaluator.evaluate(snapshot, null, null, reaches(V, T, 3, List.of())).verdict())
                .isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(evaluator.evaluate(snapshot, null, null, reaches(U, T, 3, List.of())).verdict())
                .isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void namingTheLinkTypeAdmitsIt() {
        assertThat(evaluator.evaluate(snapshot, null, null, reaches(V, T, 3, List.of(TYPE))).verdict())
                .isEqualTo(ClaimVerdict.CONFIRMED);
    }
}
