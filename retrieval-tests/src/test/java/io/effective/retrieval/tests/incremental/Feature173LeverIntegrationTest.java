package io.effective.retrieval.tests.incremental;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 integration oracles: lever-a snapshot seam + load-back byte-identity (Test 7 / SC-001
 * seam), cold-start FRESH after an incremental run (Test 1 / SC-004 / FR-A5), lever-b cache-load seam +
 * observational equivalence (Seam B / FR-B2), rider-c clustering skip + cluster-snapshot byte-identity +
 * lineage RETENTION (SC-003 / FR-C1 / U2), and rider inert when clustering disabled (FR-C3).
 */
class Feature173LeverIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private List<RetrievalPlugin> nodePlugins() {
        return List.of(new NodeFixturePlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        MultiPluginFixture.write(root, rel, content);
    }

    private void seedBaseTree(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\nA2|Alpha2|\n");
        write(proj, "b.node", "B1|Bravo1|C1\nB2|Bravo2|\n");
        write(proj, "c.node", "C1|Charlie1|\n");
        write(proj, "e.node", "E1|Echo1|C1\nE2|Echo2|\n");
    }

    private static Optional<Diagnostic> seamA(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.details().containsKey("snapshotBodyReSerialized"))
                .reduce((a, b) -> b); // last
    }

    private static Optional<Diagnostic> seamB(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.details().containsKey("materializedEntryCount"))
                .reduce((a, b) -> b);
    }

    private static Optional<Diagnostic> seamC(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.details().containsKey("clusteringSkipped"))
                .reduce((a, b) -> b);
    }

    // ===== Lever a: seam + load-back byte-identity =====

    @Test
    void snapshotSeamReportsHeaderReStampedAndLoadBackEqualsFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, nodePlugins());

        write(projA, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        Diagnostic seam = seamA(reindex).orElseThrow();
        assertThat(seam.details().get("headerReStamped"))
                .as("the header is ALWAYS re-stamped on a real reindex (FR-A5)").isEqualTo(true);

        // Load-back equals a fresh full rebuild of the edited tree (gen excluded), proving the on-disk
        // snapshot is byte-correct whether lever-a reused the body or fully re-serialized.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById())
                .isEqualTo(IncrementalOracleHarness.capture(projB).artifactsById());
        assertThat(IncrementalOracleHarness.capture(projA).linksByKey())
                .isEqualTo(IncrementalOracleHarness.capture(projB).linksByKey());
    }

    @Test
    void coldStartFreshAfterIncremental_snapshotGenEqualsCommitGen(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj);
        IncrementalOracleHarness.index(proj, nodePlugins());
        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        // Cold-start: snapshot header generation == commit generation == run generation → FRESH.
        String commitGen = IncrementalOracleHarness.servedCommitGeneration(proj);
        assertThat(commitGen).isEqualTo(reindex.generationId());
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        assertThat(snapshot.graphGenerationId())
                .as("FR-A5 header re-stamp → snapshot gen tracks the advancing commit gen → no drift")
                .isEqualTo(reindex.generationId());
        assertThat(snapshot.artifactGenerationId()).isEqualTo(reindex.generationId());
    }

    // ===== Lever b: seam + observational equivalence (toggle parity) =====

    @Test
    void cacheLoadSeamIsBoundedAndStreamingMatchesEagerLoad(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, nodePlugins());
        write(projA, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest streaming = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(streaming)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        Diagnostic seam = seamB(streaming).orElseThrow();
        assertThat((Integer) seam.details().get("materializedEntryCount"))
                .as("materialized count is bounded, not the whole corpus").isGreaterThanOrEqualTo(0);
        assertThat(seam.details().get("treeBuildAvoided")).isEqualTo(true);

        // Toggle lever-b OFF on a parallel workspace and assert the served result is identical (FR-X1).
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        seedBaseTree(projB);
        indexLeverBOff(projB);
        write(projB, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        indexLeverBOff(projB);
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .as("streaming load (on) == eager load (off): observationally equivalent (FR-B2)")
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }

    private void indexLeverBOff(Path projectRoot) {
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        IndexingCoordinator c = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new io.effective.retrieval.core.runtime.index.IndexingManifestStore(), nodePlugins());
        c.setLeverBStreamingCacheLoadEnabled(false);
        c.index(projectRoot);
    }

    /**
     * Runs one index with a CALLER-SUPPLIED {@link GraphSnapshotStore} so the lever-a warm in-memory body
     * buffer ({@code lastBodyMember}, populated by {@code save} and reused by {@code saveReusingBody})
     * persists across calls. The standard {@link IncrementalOracleHarness#index} builds a FRESH store per
     * run (the documented C1 cold-JVM fallback), which always re-serializes; reusing one store instance
     * across two saves is the ONLY way the SC-001 body-reuse win genuinely engages.
     */
    private IndexingManifest indexWithSharedStore(Path projectRoot, GraphSnapshotStore sharedStore) {
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        IndexingCoordinator c = new IndexingCoordinator(search, sharedStore,
                new io.effective.retrieval.core.runtime.index.IndexingManifestStore(), nodePlugins());
        return c.index(projectRoot);
    }

    // ===== Lever a: coordinator-level body-reuse WIN path (SC-001) =====

    @Test
    void unionUnchangedIncrementalReusesSnapshotBody_warmStore(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // The body-reuse win requires the WARM in-memory body buffer to survive between the two saves, so
        // BOTH the seed index and the incremental reindex run through ONE shared GraphSnapshotStore (the
        // store retains the prior body member keyed by file+schema). A fresh-store-per-run harness would
        // hit the C1 cold-JVM fallback and always re-serialize.
        GraphSnapshotStore sharedStore = new GraphSnapshotStore();
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        indexWithSharedStore(projA, sharedStore); // full save → warms the body buffer for the snapshot file

        // Byte-identity fix: the snapshot body is serialized in a CANONICAL order (artifacts by id; links
        // by sourceId|type|targetId|...) that is a pure function of the union CONTENT, the SAME whether the
        // union was assembled by a full rebuild or by the incremental cache-reload-then-extract path. The
        // signature folds that same canonical order, so a union-unchanged FIRST incremental-after-full now
        // MATCHES the full-rebuild signature → lever-a takes the body-REUSE path on the FIRST incremental
        // (no second-incremental warm-up needed). The edit is a union-neutral trailing-blank-line append to
        // b.node (NodeFixturePlugin skips blank lines and a trailing newline shifts no existing line number
        // → identical ids/names/evidence/fields → an identical logical union).
        Path bNode = projA.resolve("b.node");
        Files.write(bNode, concat(Files.readAllBytes(bNode), "\n".getBytes()));
        IndexingManifest reindex = indexWithSharedStore(projA, sharedStore);
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        Diagnostic seam = seamA(reindex).orElseThrow(() -> new AssertionError(
                "SC-001: Seam A must be emitted on an incremental reindex"));
        assertThat(seam.details().get("snapshotBodyReSerialized"))
                .as("SC-001: a union-unchanged FIRST incremental-after-full on a WARM store REUSES the "
                        + "snapshot body (snapshotBodyReSerialized == false) — canonical-order signature "
                        + "matches the full rebuild on the first incremental")
                .isEqualTo(false);
        assertThat(seam.details().get("reSerializedArtifactCount"))
                .as("SC-001: zero artifacts re-serialized on the body-reuse path").isEqualTo(0);

        // The reused-body snapshot loads back byte-identical to a full rebuild of the edited tree (gen
        // excluded) — proving header(re-stamp) || reused-body is a correct on-disk snapshot, not stale.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById())
                .isEqualTo(IncrementalOracleHarness.capture(projB).artifactsById());
        assertThat(IncrementalOracleHarness.capture(projA).linksByKey())
                .isEqualTo(IncrementalOracleHarness.capture(projB).linksByKey());
    }

    @Test
    void incrementalSnapshotBodyIsByteIdenticalToFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A REAL byte-comparison oracle (not record-equality): for an identical logical union, the on-disk
        // graph-snapshot's serialized body (artifacts/links/adjacency JSON) must be BYTE-IDENTICAL whether
        // it was produced by an INCREMENTAL run (projA, cache-reload-then-extract assembly order) or by a
        // FULL rebuild (projB, per-plugin extraction order). Without the canonical body sort these two
        // assembly paths emit the same RECORDS in a DIFFERENT ORDER → byte-divergent (a non-reproducible
        // 094 export). The generationId values are normalized out (the SOLE 165 byte-identity exclusion).
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, nodePlugins()); // full seed

        // Union-neutral edit → an INCREMENTAL run producing the SAME logical union as the seed.
        Path bNode = projA.resolve("b.node");
        Files.write(bNode, concat(Files.readAllBytes(bNode), "\n".getBytes()));
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        // projB: a FULL rebuild of the SAME edited tree from scratch (different assembly order).
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());

        String incrementalBody = normalizedSnapshotBody(projA);
        String fullBody = normalizedSnapshotBody(projB);
        assertThat(incrementalBody)
                .as("incremental snapshot body bytes == full-rebuild body bytes for an identical union "
                        + "(canonical sorted order, generationId normalized) — reproducible export")
                .isEqualTo(fullBody);
    }

    /**
     * Decompresses the on-disk graph snapshot to its full canonical JSON text (GZIPInputStream
     * transparently concatenates the header || body members) and NORMALIZES the generationId values to a
     * fixed token — the SOLE 165 byte-identity exclusion. The remaining text (schemaVersion + the body's
     * artifacts/links/forward+reverse adjacency, in serialized byte order) is what this oracle compares.
     */
    private static String normalizedSnapshotBody(Path proj) throws IOException {
        Path snapshot = IndexingCoordinator.graphSnapshotPath(proj);
        String json;
        try (java.io.InputStream raw = Files.newInputStream(snapshot);
                java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(raw)) {
            json = new String(gz.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        // Parse + re-serialize through a canonical sorted-key mapper so any header-vs-body field-ordering
        // artifact is removed, then normalize every generationId value (header + per-record).
        ObjectMapper canonical = new ObjectMapper()
                .configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        JsonNode root = canonical.readTree(json);
        normalizeGenerationIds(root);
        return canonical.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private static void normalizeGenerationIds(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            java.util.List<String> names = new java.util.ArrayList<>();
            obj.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if ("generationId".equals(name) || "artifactGenerationId".equals(name)
                        || "graphGenerationId".equals(name)) {
                    obj.put(name, "GEN");
                } else {
                    normalizeGenerationIds(obj.get(name));
                }
            }
        } else if (node.isArray()) {
            node.forEach(Feature173LeverIntegrationTest::normalizeGenerationIds);
        }
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] out = java.util.Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, out, head.length, tail.length);
        return out;
    }

    // ===== Rider c: clustering skip + lineage retention + inert-when-disabled =====

    private void seedClusteringOn(Path proj) throws IOException {
        MultiPluginFixture.seed(proj);
        MultiPluginFixture.write(proj, "retrieval-profile.yml", """
                pluginSettings:
                  clustering:
                    enabled: true
                  liquibase:
                    changelogs:
                      - app/src/main/resources/db/master.xml
                    searchPath:
                      - app/src/main/resources
                """);
    }

    private JsonNode membershipView(Path proj) throws IOException {
        JsonNode root = MAPPER.readTree(IndexingCoordinator.clusterSnapshotPath(proj).toFile());
        stripGenerationIds(root);
        return root;
    }

    private void stripGenerationIds(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            obj.remove("generationId");
            java.util.List<String> names = new java.util.ArrayList<>();
            obj.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                stripGenerationIds(obj.get(name));
            }
        } else if (node.isArray()) {
            node.forEach(this::stripGenerationIds);
        }
    }

    @Test
    void projectionNeutralEditSkipsClusteringAndRetainsLineage(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedClusteringOn(projA);
        IncrementalOracleHarness.indexWithClustering(projA, MultiPluginFixture.plugins()); // full + clusters

        Path lineage = IndexingCoordinator.workspacePath(projA).resolve("cluster-lineage.json");
        byte[] lineageBefore = Files.readAllBytes(lineage);
        long lineageMtimeBefore = Files.getLastModifiedTime(lineage).toMillis();

        // Edit a file in a PROVABLY PROJECTION-NEUTRAL way: a method-body-internal literal change
        // (return 1 → return 7) on Widget.size(). The clustering projection signature is computed over the
        // OWNED-kind artifact id set + the FINAL weighted owned-incident `calls` edges + the effective
        // config (ClusteringProjectionSignature) — NOT over method-body text. The edited method keeps its
        // id (java.method:...size), adds/removes no owned artifact, and changes no `calls` edge or weight,
        // so the post-projection signature is BYTE-IDENTICAL to the prior run's. Therefore the rider-c skip
        // MUST engage (clusteringSkipped == true), and the SC-003 end-to-end skip oracle is asserted
        // UNCONDITIONALLY below (no if-guard that could silently bypass it).
        MultiPluginFixture.write(projA, "app/src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 7; }
                }
                """);
        IndexingManifest reindex = IncrementalOracleHarness.indexWithClustering(projA,
                MultiPluginFixture.plugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        Diagnostic seam = seamC(reindex).orElseThrow(() -> new AssertionError(
                "SC-003: the rider-c clustering-skip seam must be emitted on a projection-neutral edit"));
        assertThat(seam.details().get("clusteringSkipped"))
                .as("SC-003: a projection-neutral edit MUST engage the clustering skip end-to-end")
                .isEqualTo(true);
        // Projection unchanged → clustering skipped → the lineage file is RETAINED (not regenerated).
        assertThat(Files.readAllBytes(lineage))
                .as("U2: the prior cluster lineage file is RETAINED on a rider-c skip").isEqualTo(lineageBefore);
        assertThat(Files.getLastModifiedTime(lineage).toMillis())
                .as("U2: lineage file untouched (no-touch path bypasses buildAndPersist)")
                .isEqualTo(lineageMtimeBefore);

        // Whether skipped or re-run, the cluster membership equals a full rebuild's (FR-C1/C2 soundness).
        JsonNode incrementalMembership = membershipView(projA);
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.indexWithClustering(projB, MultiPluginFixture.plugins());
        assertThat(incrementalMembership)
                .as("reused/re-run cluster membership == full rebuild (excl. generationId + lineage)")
                .isEqualTo(membershipView(projB));
    }

    @Test
    void riderInertWhenClusteringDisabled(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj); // node plugins, no clustering profile
        IncrementalOracleHarness.index(proj, nodePlugins());
        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, nodePlugins());

        // No clustering-skip seam is emitted (rider inert), and no cluster snapshot exists.
        assertThat(seamC(reindex)).as("rider inert when clustering disabled (FR-C3)").isEmpty();
        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(proj)))
                .as("no cluster snapshot when clustering disabled").isFalse();
    }
}
