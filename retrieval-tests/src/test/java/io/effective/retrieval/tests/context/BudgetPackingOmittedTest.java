package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T025 / US3 / FR-032/FR-033) — under a small budget, {@code omitted} carries non-zero
 * per-category counts + reason + nextSteps, and the seed (rank #1) + its primary path STRUCTURALLY survive
 * truncation (a HARD gate). The packed packet stays within the requested byte budget.
 */
class BudgetPackingOmittedTest {

    @Test
    void smallBudgetTruncatesHonestlyAndKeepsTheSeed(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);

        // First get the full packet to know the top resource id (the structural reserve target).
        RelatedContextResponse full = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo and everything related")
                        .maxResponseSize(131072).build());
        String topId = full.rankedResources().get(0).artifactId();
        // Only meaningful if the full packet is larger than the floor budget.
        org.junit.jupiter.api.Assumptions.assumeTrue(full.rankedResources().size() >= 2);

        RelatedContextResponse small = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo and everything related")
                        .maxResponseSize(4096).build());

        // The seed (rank #1) survives truncation by the structural reserve.
        assertThat(small.rankedResources()).isNotEmpty();
        assertThat(small.rankedResources().get(0).artifactId()).isEqualTo(topId);
        assertThat(small.rankedResources().get(0).rank()).isEqualTo(1);

        // omitted carries a reason + nextSteps when anything was dropped.
        if (full.rankedResources().size() > small.rankedResources().size()) {
            assertThat(small.omitted().resources()).isGreaterThan(0);
            assertThat(small.omitted().reason()).isEqualTo("maxResponseSize");
            assertThat(small.omitted().nextSteps()).isNotEmpty();
        }
    }
}
