package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.Fixture502;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.RecordingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.lang.reflect.Field;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 502 (FR-001, FR-002, TQ-007, TQ-008): a FRESH index builds its validation summary from the
 * snapshot the run built, without reading the file it just saved. The result is the same summary the disk
 * path builds. A run that built no snapshot still takes the disk path.
 *
 * <p>The service gets its OWN counting snapshot store, separate from the coordinator's, so every counted
 * {@code load} is a load the service made for the summary.
 */
class ValidationSummaryInMemorySnapshotTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path root;

    @Test
    void aFreshIndexBuildsTheDiskPathsSummaryWithoutReadingTheSnapshotBack() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        RecordingGraphSnapshotStore serviceStore = new RecordingGraphSnapshotStore();
        RetrievalService service = fixture.service(serviceStore);

        RetrievalStatus status = service.indexProjectForced(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(serviceStore.loads()).as("no read-back of the just-saved snapshot").isZero();
        IndexingValidationSummary inMemory = status.validationSummary();
        IndexingManifest manifest = fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        IndexingValidationSummary fromDisk =
                service.validationSummary(root, manifest, "FRESH", inMemory.elapsedMillis());
        assertThat(serviceStore.loads()).as("the oracle itself reads the file once").isEqualTo(1);
        assertThat(inMemory).isEqualTo(fromDisk);
        assertThat(JSON.writeValueAsString(inMemory)).isEqualTo(JSON.writeValueAsString(fromDisk));
        assertThat(inMemory.linkTypeCounts()).containsExactly(entry("calls", 23), entry("uses", 7));
        assertThat(inMemory.graphLinkCount()).isEqualTo(30);
        assertThat(inMemory.graphGenerationId()).isEqualTo(manifest.generationId());
    }

    /**
     * Lever A (diff gate r1, Opus): a union-unchanged incremental run in a warm JVM saves by REUSING the
     * previous body member, so the file's body is the earlier run's while the handed-over snapshot is this
     * run's. The summary reads only header generation ids and link types and counts, so it must still equal
     * the disk path's, with no read-back.
     */
    @Test
    void aBodyReuseRunBuildsTheDiskPathsSummaryWithoutReadingTheSnapshotBack() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        RecordingGraphSnapshotStore serviceStore = new RecordingGraphSnapshotStore();
        RetrievalService service = fixture.service(serviceStore);
        RetrievalStatus first = service.indexProjectForced(root);
        // The text changes, the extracted artifacts and links do not: the canonical union is unchanged.
        fixture.touch(Fixture502.NAMES.get(5));
        int loadsBefore = serviceStore.loads();

        RetrievalStatus reused = service.indexProject(root);

        assertThat(reused.freshness()).isEqualTo("FRESH");
        assertThat(fixture.coordinatorStore.bodyReuses()).as("lever A reused the body member").isEqualTo(1);
        assertThat(serviceStore.loads() - loadsBefore).as("no read-back on the reuse route").isZero();
        IndexingValidationSummary inMemory = reused.validationSummary();
        IndexingManifest manifest = fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(inMemory.graphGenerationId()).isEqualTo(manifest.generationId())
                .isNotEqualTo(first.validationSummary().graphGenerationId());
        IndexingValidationSummary fromDisk =
                service.validationSummary(root, manifest, "FRESH", inMemory.elapsedMillis());
        assertThat(inMemory).isEqualTo(fromDisk);
        assertThat(JSON.writeValueAsString(inMemory)).isEqualTo(JSON.writeValueAsString(fromDisk));
        assertThat(inMemory.linkTypeCounts()).containsExactly(entry("calls", 23), entry("uses", 7));
    }

    /**
     * US2 AS1 (diff gate r1, Opus): on the server's wiring, where the coordinator and the service share ONE
     * {@link CachingGraphSnapshotStore}, a FRESH re-index parses nothing into the cache. Before 502 the
     * summary's read-back replaced the entry with the new file's parse. Now the entry is left as it was, and
     * the cache's (path, mtime, size, generation) key makes the next load parse the new file. So the parse
     * moves to the first query; it is not skipped, and a stale snapshot is never served.
     */
    @Test
    void onTheServersSharedCachingStoreAReindexLeavesTheCacheAsItWas() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        CachingGraphSnapshotStore shared = new CachingGraphSnapshotStore();
        RetrievalService service = fixture.serviceSharing(shared);
        service.indexProjectForced(root);
        Path file = IndexingCoordinator.graphSnapshotPath(root);
        GraphSnapshot primed = shared.load(file);
        assertThat(shared.load(file)).as("primed: the second load is a cache hit").isSameAs(primed);

        RetrievalStatus reindexed = service.indexProjectForced(root);

        assertThat(reindexed.freshness()).isEqualTo("FRESH");
        assertThat(cachedEntry(shared)).as("the re-index parsed nothing into the cache").isSameAs(primed);
        GraphSnapshot next = shared.load(file);
        assertThat(next).as("the stale entry is not served").isNotSameAs(primed);
        assertThat(next.graphGenerationId()).isEqualTo(reindexed.validationSummary().graphGenerationId())
                .isNotEqualTo(primed.graphGenerationId());
        assertThat(cachedEntry(shared)).isSameAs(next);
    }

    private static Object cachedEntry(CachingGraphSnapshotStore store) throws ReflectiveOperationException {
        Field cached = CachingGraphSnapshotStore.class.getDeclaredField("cached");
        cached.setAccessible(true);
        return cached.get(store);
    }

    @Test
    void aNoopIndexStillBuildsItsSummaryFromTheFile() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        RecordingGraphSnapshotStore serviceStore = new RecordingGraphSnapshotStore();
        RetrievalService service = fixture.service(serviceStore);
        service.indexProjectForced(root);
        int before = serviceStore.loads();

        RetrievalStatus noop = service.indexProject(root);

        assertThat(noop.freshness()).isEqualTo("FRESH");
        assertThat(noop.diagnostics()).anyMatch(d -> IndexDiagnosticCodes.INCREMENTAL_NOOP.equals(d.code()));
        assertThat(serviceStore.loads() - before).as("the NOOP route built no snapshot: one disk read").isEqualTo(1);
        IndexingValidationSummary summary = noop.validationSummary();
        GraphSnapshot onDisk = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(summary.graphGenerationId()).isEqualTo(onDisk.graphGenerationId());
        assertThat(summary.artifactGenerationId()).isEqualTo(onDisk.artifactGenerationId());
        assertThat(summary.graphLinkCount()).isEqualTo(30);
        assertThat(summary.linkTypeCounts()).containsExactly(entry("calls", 23), entry("uses", 7));
        assertThat(summary.diagnosticCounts()).containsKey(IndexDiagnosticCodes.INCREMENTAL_NOOP);
    }

    @Test
    void aShrinkRefusalReadsNothingAndHasNoSummary() throws Exception {
        Fixture502 fixture = Fixture502.wholeProject(root);
        RecordingGraphSnapshotStore serviceStore = new RecordingGraphSnapshotStore();
        RetrievalService service = fixture.service(serviceStore);
        service.indexProjectForced(root);
        fixture.shrink();
        fixture.touch(Fixture502.NAMES.get(0));
        int before = serviceStore.loads();

        RetrievalStatus refused = service.indexProject(root);

        assertThat(refused.freshness()).isEqualTo("FAILED");
        assertThat(refused.validationSummary()).isNull();
        assertThat(serviceStore.loads() - before).isZero();
    }

    @Test
    void theFourArgumentSummaryKeepsTheDiskPathAndItsFailureFallback() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        RecordingGraphSnapshotStore serviceStore = new RecordingGraphSnapshotStore();
        RetrievalService service = fixture.service(serviceStore);
        service.indexProjectForced(root);
        IndexingManifest manifest = fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();

        assertThat(service.validationSummary(root, manifest, "FRESH", 7L)).isNotNull();
        assertThat(serviceStore.loads()).isEqualTo(1);
        serviceStore.failLoadsWith(new IllegalStateException("unreadable snapshot"));
        assertThat(service.validationSummary(root, manifest, "FRESH", 7L))
                .as("252: a load failure on the disk path is logged and yields no summary").isNull();
        assertThat(serviceStore.loads()).isEqualTo(2);
    }
}
