package io.effective.retrieval.graph.snapshot.testutil;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Shared fixtures for feature 054/055 graph-snapshot tests.
 *
 * <p>Feature 055 migration notes:
 * <ul>
 *   <li>{@code adjacencyMentionsEdgesAbsentFromLinks} has been deleted. After
 *       055, the {@link InMemoryGraphSnapshot.Builder} always rebuilds adjacency
 *       from links, making it impossible to construct a snapshot where adjacency
 *       and links disagree. The tests that relied on that fixture (T012b,
 *       T017, T018 adjacency-vs-links distinction) were testing an invariant that
 *       no longer applies — the interface only exposes adjacency-driven access via
 *       {@code neighborsOut}/{@code neighborsIn}.</li>
 *   <li>{@code inMemorySnapshotWith}, {@code sampleInMemorySnapshot}, and
 *       {@code largeRandomSnapshot} are new helpers for Phase C test migrations
 *       (T006).</li>
 * </ul>
 */
public final class MigrationFixtures {

    public static final String GENERATION = "054-migration-test";

    private MigrationFixtures() {
    }

    // ===== T006: New Builder-based fixture helpers =====

    /**
     * Returns a fixed 5-node / 7-edge graph used by
     * {@code GraphSnapshotInterfaceContractTest} and several Phase C migrations.
     * Node IDs are {@code java.class:Sample0} .. {@code java.class:Sample4}.
     * The 7 edges of type {@code calls} follow a deterministic pattern that
     * exercises both forward and reverse adjacency, including multiple
     * out-edges from a single node and a back-edge.
     *
     * <pre>
     *   Sample0 → Sample1 (calls)
     *   Sample0 → Sample2 (calls)
     *   Sample1 → Sample3 (calls)
     *   Sample2 → Sample3 (calls)
     *   Sample3 → Sample4 (calls)
     *   Sample1 → Sample4 (calls)
     *   Sample4 → Sample0 (calls)   ← back-edge / cycle
     * </pre>
     */
    public static GraphSnapshot sampleInMemorySnapshot() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            artifacts.add(artifact("java.class:Sample" + i));
        }
        List<Link> links = List.of(
                link("java.class:Sample0", "java.class:Sample1", "calls"),
                link("java.class:Sample0", "java.class:Sample2", "calls"),
                link("java.class:Sample1", "java.class:Sample3", "calls"),
                link("java.class:Sample2", "java.class:Sample3", "calls"),
                link("java.class:Sample3", "java.class:Sample4", "calls"),
                link("java.class:Sample1", "java.class:Sample4", "calls"),
                link("java.class:Sample4", "java.class:Sample0", "calls"));
        return new GraphSnapshotStore().build(GENERATION, GENERATION, artifacts, links);
    }

    /**
     * Returns a large pseudo-random graph with {@code artifactCount} artifacts
     * and {@code linkCount} links. IDs follow the pattern
     * {@code java.class:Random{i}}. Used by T009 stress cases.
     *
     * @param seed reproduces the same graph deterministically across JVM runs.
     */
    public static GraphSnapshot largeRandomSnapshot(int artifactCount, int linkCount, long seed) {
        Random rng = new Random(seed);
        List<Artifact> artifacts = new ArrayList<>(artifactCount);
        for (int i = 0; i < artifactCount; i++) {
            artifacts.add(artifact("java.class:Random" + i));
        }
        List<Link> links = new ArrayList<>(linkCount);
        for (int i = 0; i < linkCount; i++) {
            int src = rng.nextInt(artifactCount);
            int tgt = rng.nextInt(artifactCount);
            links.add(link("java.class:Random" + src, "java.class:Random" + tgt, "calls"));
        }
        return new GraphSnapshotStore().build(GENERATION, GENERATION, artifacts, links);
    }

    // ===== Existing helpers (unchanged) =====

    /**
     * Build a single artifact suitable for use in migration-test fixtures. Uses
     * minimal evidence and a deterministic generation ID. The artifact kind is
     * derived from the ID prefix (text before {@code :}).
     */
    public static Artifact artifact(String id) {
        String kind = id.contains(":") ? id.substring(0, id.indexOf(':')) : "java.class";
        String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        return new Artifact(id, kind, "root", name, name, "fixture-summary", "",
                "src/Fixture.java", Map.of(), "graph-test", GENERATION,
                List.of(new Evidence("graph-test", "src/Fixture.java", 1, 1, id,
                        "fixture", Confidence.EXACT)));
    }

    /**
     * Build a single link with deterministic ID, evidence, and confidence. Matches
     * the pattern used by existing graph-snapshot tests.
     *
     * <p><strong>Synthetic evidence warning.</strong> The returned link carries a
     * placeholder {@link Evidence} record pointing at {@code src/Fixture.java:1-1}.
     * Migration tests (T012b/T017/T018) are behavioral, not evidence-content
     * tests. Do not reuse this helper in tests that assert exact evidence
     * fields — write a focused fixture there instead.
     */
    public static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "fixture", Map.of(), "graph-test", GENERATION,
                List.of(new Evidence("graph-test", "src/Fixture.java", 1, 1,
                        sourceId + " -> " + targetId, "fixture", Confidence.EXACT)));
    }
}
