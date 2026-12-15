package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.runtime.coverage.CoveragePageRequest;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoveragePublicationTest {
    @TempDir Path root;

    @Test void sameEpochChecksRemainReadableThroughoutARefresh() throws Exception {
        try (var f = new GenerationFixture(root)) {
            f.coordinator.index(root);
            var prior = GenerationPublication.inspect(root);
            assertThat(prior.reusable()).isTrue();
            var request = new CoveragePageRequest(null, page -> 1);
            var first = f.service.getTestCoveragePage(GenerationFixture.A, request);
            assertThat(first.view().status()).isEqualTo("ok");
            var checking = GenerationPublication.beginChecking(f.workspace(), prior);
            assertThat(GenerationPublication.inspect(root).checking()).isTrue();
            try {
                assertThat(f.service.getTestCoveragePage(GenerationFixture.A, request)).isEqualTo(first);
            } finally {
                GenerationPublication.completeCheck(f.workspace(), checking);
            }
            var replay = f.service.getTestCoveragePage(GenerationFixture.A, new CoveragePageRequest(null, page -> {
                var start = GenerationPublication.inspect(root);
                var step = GenerationPublication.beginChecking(f.workspace(), start);
                GenerationPublication.completeCheck(f.workspace(), step);
                return 1;
            }));
            var after = GenerationPublication.inspect(root);
            assertThat(after.epoch()).isNotEqualTo(prior.epoch());
            assertThat(after.servingEpoch()).isEqualTo(prior.servingEpoch());
            assertThat(replay).isEqualTo(first);
        }
    }

    @Test void replacementDuringSizingFailsClosedEvenWithTheSameGeneration() throws Exception {
        try (var f = new GenerationFixture(root)) {
            f.coordinator.index(root);
            var prior = GenerationPublication.inspect(root);
            var request = new CoveragePageRequest(null, page -> {
                ImpactPublicationFixture.publish(root, prior.generation());
                return 1;
            });
            assertThatThrownBy(() -> f.service.getTestCoveragePage(GenerationFixture.A, request))
                    .isInstanceOf(IndexAttemptFailure.class);
            var after = GenerationPublication.inspect(root);
            assertThat(after.generation()).isEqualTo(prior.generation());
            assertThat(after.servingEpoch()).isNotEqualTo(prior.servingEpoch());
        }
    }
}
