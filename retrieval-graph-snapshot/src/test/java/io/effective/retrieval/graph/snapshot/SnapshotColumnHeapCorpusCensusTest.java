package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.Census;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.CensusRun;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.ColumnRow;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.LineItem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Feature 342 (ROADMAP #172) — the operator-local corpus census that produces the numbers in
 * {@code specs/342-snapshot-column-heap/ANALYSIS.md}.
 *
 * <p><strong>This test MUST NOT gate CI</strong> (SC-004a). {@code ~/projects/samples/openmrs-core}
 * is machine-local state, so a CI job depending on it would fail on every other machine. It is
 * tagged {@code measurement}, which this module's Surefire config already excludes
 * ({@code retrieval-graph-snapshot/pom.xml:32}); the operator entry point is
 * {@code -Dtest=SnapshotColumnHeapCorpusCensusTest} because Surefire 3.5.2's {@code excludedGroups}
 * cannot be cleanly overridden.
 *
 * <p>Absent corpus ⇒ <strong>skip with a reason naming the path</strong>, never a silent pass and
 * never a bare {@code @Disabled} (the anti-pattern at {@code M0Post054BaselineMeasurementTest.java:41-44},
 * which cannot say "skipped because the corpus is absent"). Present-but-wrong-generation ⇒
 * <strong>fail</strong>: a stale corpus is not "absent".
 *
 * <p>It emits the table; it deliberately does <strong>not</strong> write {@code ANALYSIS.md}. That
 * document is a deliberate commit step at a named HEAD, not a test side effect (US3 / Decision 7).
 */
@Sequential
@Tag("measurement")
@DisplayName("342 snapshot column heap census — OpenMRS corpus (operator-local)")
class SnapshotColumnHeapCorpusCensusTest {

    private static final String EXPECTED_GENERATION = "generation-857499d6-0b36-4f28-ba48-2113f8b34400";
    private static final long EXPECTED_ARTIFACT_COUNT = 42_140L;
    private static final long EXPECTED_GRAPH_LINK_COUNT = 80_369L;
    private static final long EXPECTED_ON_DISK_BYTES = 7_625_448L;

    /** The subset of a run that is cheap to hold across a second run (no identity maps). */
    private record Result(List<ColumnRow> columns,
                          List<LineItem> residual,
                          Map<String, Long> excludedCounts,
                          long left,
                          long right,
                          int reached) {
    }

    @Test
    @DisplayName("both walks agree on the named generation, twice, and the table is emitted")
    void censusTheNamedOpenMrsGeneration() throws IOException {
        Path root = Path.of(System.getProperty("er.openmrs.root",
                System.getProperty("user.home") + "/projects/samples/openmrs-core"));
        // IndexingCoordinator.java:370-381 — inlined rather than depending on retrieval-core-runtime,
        // which this module's test tree does not (and per the plan must not) pull in.
        Path snapshotPath = root.resolve(".effective-retrieval").resolve("graph-snapshot.json");

        assumeTrue(Files.exists(snapshotPath),
                "342 corpus census SKIPPED: no snapshot at " + snapshotPath
                        + " (operator-local state; set -Der.openmrs.root=<openmrs-core> to point"
                        + " elsewhere). This measurement MUST NOT gate CI — SC-004a.");

        GraphSnapshot loaded = new GraphSnapshotStore().load(snapshotPath);
        // Test-only downcast, in the owning package. Production GraphSnapshotStore is unchanged and
        // still iterates via the interface; this does not weaken that contract.
        assertThat(loaded).isInstanceOf(InMemoryGraphSnapshot.class);
        InMemoryGraphSnapshot snapshot = (InMemoryGraphSnapshot) loaded;

        if (!EXPECTED_GENERATION.equals(snapshot.graphGenerationId())) {
            fail("342 corpus census: " + snapshotPath + " carries graphGenerationId '"
                    + snapshot.graphGenerationId() + "' but this feature's published numbers are"
                    + " pinned to '" + EXPECTED_GENERATION + "'. A stale corpus is not 'absent':"
                    + " re-index, or publish against the generation you actually measured.");
        }

        long onDisk = Files.size(snapshotPath);
        assertThat(snapshot.artifactCount()).isEqualTo(EXPECTED_ARTIFACT_COUNT);
        // linkIds.length is the CANONICALISED live graph, i.e. graphLinkCount (80,369) — not the
        // emitted linkCount (118,113). FR-008: the live columns are sized to this one.
        assertThat(snapshot.linkCount()).isEqualTo(EXPECTED_GRAPH_LINK_COUNT);
        assertThat(onDisk).isEqualTo(EXPECTED_ON_DISK_BYTES);

        Result first = measure(snapshot, 1);
        Result second = measure(snapshot, 2);

        // T029 two-run check, BEFORE ANALYSIS.md is written: a document committed from a single run
        // is a lab paste if the second run disagrees.
        assertThat(second.columns()).isEqualTo(first.columns());
        assertThat(second.residual()).isEqualTo(first.residual());
        assertThat(second.excludedCounts()).isEqualTo(first.excludedCounts());
        assertThat(second.left()).isEqualTo(first.left());
        assertThat(second.right()).isEqualTo(first.right());
        assertThat(first.left()).isEqualTo(first.right());

        System.out.println("342 corpus provenance"
                + " | corpus=" + snapshotPath
                + " | generationId=" + snapshot.graphGenerationId()
                + " | artifactGenerationId=" + snapshot.artifactGenerationId()
                + " | artifactCount=" + snapshot.artifactCount()
                + " | graphLinkCount=" + snapshot.linkCount()
                + " | onDiskBytes=" + onDisk + " (stat -f%z)"
                + " | maxHeapBytes=" + Runtime.getRuntime().maxMemory());
        System.out.println("342 idTable/idToHandle identity overlap = " + idIdentityOverlap(snapshot)
                + " of " + snapshot.idTable.length + " idTable slots and "
                + snapshot.idToHandle.size() + " map keys");
    }

    private static Result measure(InMemoryGraphSnapshot snapshot, int runOrdinal) {
        CensusRun run = SnapshotColumnHeapWalker.run(snapshot);
        System.out.println("=== 342 census run " + runOrdinal + " ===");
        System.out.println(SnapshotColumnHeapWalker.renderTable(run));
        Census census = run.census();
        return new Result(census.columns(), census.residualLineItems(),
                census.excludedCategoryCounts(), run.leftTotal(), run.rightTotal(),
                run.reachedObjectCount());
    }

    /**
     * Count of {@code idToHandle} keys that are {@code ==} to an {@code idTable} element. Without
     * it, a small {@code idToHandle} byte figure reads as "the map is cheap" when it actually means
     * "its keys were already charged to idTable" (spec Facts needed).
     */
    private static int idIdentityOverlap(InMemoryGraphSnapshot snapshot) {
        Map<String, Boolean> ids = new IdentityHashMap<>();
        for (String id : snapshot.idTable) {
            if (id != null) {
                ids.put(id, Boolean.TRUE);
            }
        }
        int overlap = 0;
        for (String key : snapshot.idToHandle.keySet()) {
            if (ids.containsKey(key)) {
                overlap++;
            }
        }
        return overlap;
    }
}
