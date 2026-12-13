package quality;

import static org.assertj.core.api.Assertions.assertThat;

import contract.ContractSnapshotSupport;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.ManifestValidationSummaryMapper;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel.LinkResolution;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Feature 264 (T013 / US3, FR-009 / SC-004): the fixture-pinned, single-tested-constant regression gate on
 * the link-resolution rate. It drives the metric through the REAL persistence path
 * ({@link IndexingManifestStore#load} &rarr; {@link ManifestValidationSummaryMapper#toSummary} &rarr;
 * {@link LinkResolutionReadModel#fromSummary}) — NOT a hand-built summary — so the gate guards regressions
 * in the mapper/persistence path, not just the pure function. The gate is a REGRESSION DETECTOR on a
 * controlled fixture (mirroring {@code FindUnreferencedHighZeroIncomingTest}), NOT a hard floor on real
 * corpora — so a corpus's legitimate framework-driven dangling rate never false-alarms.
 */
class LinkResolutionRegressionGateTest {

    private final IndexingManifestStore store = new IndexingManifestStore();
    private final ManifestValidationSummaryMapper mapper = new ManifestValidationSummaryMapper();
    private final LinkResolutionReadModel model = new LinkResolutionReadModel();

    // (a) baseline passes the gate at/above the threshold.
    @Test
    void baselineFixtureMeetsTheThresholdOnTheRealPersistencePath() {
        LinkResolution baseline = computeViaRealChain("baseline-index-manifest.json");

        Double rate = baseline.resolutionRateValue();
        assertThat(rate).isNotNull();
        assertThat(rate).isEqualTo(0.800d); // pinned baseline rate.
        // The gate comparison uses the PRE-FORMAT numeric rate (FR-009), not the %.3f string.
        assertThat(rate).isGreaterThanOrEqualTo(LinkResolutionReadModel.MIN_RESOLUTION_RATE_FIXTURE);
        assertThat(LinkResolutionReadModel.meetsFixtureThreshold(rate)).isTrue();
    }

    // (b) the regressed fixture trips the SAME gate predicate the build uses (not just a numeric <).
    @Test
    void regressedFixtureFailsTheGatePredicateWhileBaselinePasses() {
        LinkResolution baseline = computeViaRealChain("baseline-index-manifest.json");
        LinkResolution regressed = computeViaRealChain("regressed-index-manifest.json");

        Double baselineRate = baseline.resolutionRateValue();
        Double regressedRate = regressed.resolutionRateValue();
        assertThat(regressedRate).isEqualTo(0.600d); // below the 0.700 threshold.

        // The real gate predicate (the one a build gate would call) accepts baseline and REJECTS regressed.
        assertThat(LinkResolutionReadModel.meetsFixtureThreshold(baselineRate)).isTrue();
        assertThat(LinkResolutionReadModel.meetsFixtureThreshold(regressedRate)).isFalse();
        // Belt-and-braces: the regressed numeric rate is strictly below the pinned threshold.
        assertThat(regressedRate).isLessThan(LinkResolutionReadModel.MIN_RESOLUTION_RATE_FIXTURE);
    }

    // (c) one direct-equality pin so the threshold cannot drift silently (mirrors the 255 pattern).
    @Test
    void thresholdConstantIsPinnedExactly() {
        assertThat(LinkResolutionReadModel.MIN_RESOLUTION_RATE_FIXTURE).isEqualTo(0.700d);
    }

    private LinkResolution computeViaRealChain(String fixtureName) {
        Path manifestFile = ContractSnapshotSupport.projectRoot()
                .resolve("tests/contract/resources/fixtures/linkResolution").resolve(fixtureName);
        IndexingManifest manifest = store.load(manifestFile).orElseThrow();
        IndexingValidationSummary summary = mapper.toSummary(manifest);
        return model.fromSummary(summary);
    }
}
