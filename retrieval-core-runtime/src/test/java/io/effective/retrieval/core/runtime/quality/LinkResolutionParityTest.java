package io.effective.retrieval.core.runtime.quality;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.ManifestValidationSummaryMapper;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel.LinkResolution;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Feature 264 (T012 / US2, FR-008 / SC-006): the {@code linkResolution} aggregate is ONE pure function over
 * the shared {@link IndexingValidationSummary}, so MCP (and any future CLI) report identical values for the
 * same generation. This drives the metric through the REAL persistence chain
 * ({@link IndexingManifestStore#load} &rarr; {@link ManifestValidationSummaryMapper#toSummary} &rarr;
 * {@link LinkResolutionReadModel#fromSummary}) over the checked-in fixtures — including the DEGRADED states
 * through the real mapper — so a mapper/summary-shape mismatch cannot false-green. It MUST NOT assert that
 * any CLI {@code loc}/{@code index_status} JSON embeds a {@code linkResolution} key (out of v1 scope).
 */
class LinkResolutionParityTest {

    private final IndexingManifestStore store = new IndexingManifestStore();
    private final ManifestValidationSummaryMapper mapper = new ManifestValidationSummaryMapper();
    private final LinkResolutionReadModel model = new LinkResolutionReadModel();

    @Test
    void baselineThroughTheRealMapperChainYieldsTheExactAggregate() {
        LinkResolution result = computeViaRealChain("baseline-index-manifest.json", false);

        assertThat(result.available()).isTrue();
        assertThat(result.generationId()).isEqualTo("gen-264-baseline");
        assertThat(result.generatedLinkCount()).isEqualTo(100);
        assertThat(result.graphLinkCount()).isEqualTo(80);
        assertThat(result.droppedLinkCount()).isEqualTo(20);
        assertThat(result.resolutionRate()).isEqualTo("0.800");
        assertThat(result.reasonCounts()).containsEntry("java.external_dependency_target", 2)
                .containsEntry("java.call_receiver_unresolved", 1)
                .containsEntry("java.recall.typed-miss", 1);
        assertThat(result.byLinkType()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of("calls", 60, "injects", 10, "writes", 30));
    }

    @Test
    void legacyNullGraphThroughTheRealMapperChainReportsFullFr005Matrix() {
        LinkResolution result = computeViaRealChain("legacy-null-graph-index-manifest.json", false);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("legacy-manifest-no-graph-link-count");
        assertThat(result.generationId()).isEqualTo("gen-264-legacy-null");
        assertThat(result.generatedLinkCount()).isEqualTo(100); // reported from the summary, not nulled.
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.droppedLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.droppedReason()).isNull();
        assertThat(result.reasonCounts()).containsEntry("java.call_receiver_unresolved", 1);
        assertThat(result.byLinkType()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of("calls", 60, "injects", 40));
    }

    @Test
    void lacksSummaryThroughTheRealMapperChainWinsWithManifestSummaryUnavailable() {
        // The lacks-summary fixture satisfies BOTH lacksPersistedSummary AND graphLinkCount==null, so the
        // real mapper chain (with the seam's lacksPersistedSummary flag) MUST resolve the broader cause.
        Path manifestFile = fixture("lacks-summary-index-manifest.json");
        IndexingManifest manifest = store.load(manifestFile).orElseThrow();
        assertThat(mapper.lacksPersistedSummary(manifest)).isTrue(); // precedence-combo precondition.
        IndexingValidationSummary summary = mapper.toSummary(manifest);
        assertThat(summary.graphLinkCount()).isNull();

        LinkResolution result = model.fromSummary(summary, true);

        assertThat(result.available()).isFalse();
        assertThat(result.unavailableReason()).isEqualTo("manifest-summary-unavailable");
        assertThat(result.generationId()).isEqualTo("gen-264-lacks-summary");
        assertThat(result.graphLinkCount()).isNull();
        assertThat(result.resolutionRate()).isEqualTo("n/a");
        assertThat(result.reasonCounts()).containsEntry("java.external_dependency_target", 1);
        assertThat(result.byLinkType()).isEmpty();
    }

    private LinkResolution computeViaRealChain(String fixtureName, boolean lacksPersistedSummary) {
        IndexingManifest manifest = store.load(fixture(fixtureName)).orElseThrow();
        IndexingValidationSummary summary = mapper.toSummary(manifest);
        return model.fromSummary(summary, lacksPersistedSummary);
    }

    private static Path fixture(String name) {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("retrieval-core-api/pom.xml"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IllegalStateException("Unable to locate project root");
        }
        return root.resolve("tests/contract/resources/fixtures/linkResolution").resolve(name);
    }
}
