package io.effective.retrieval.tests.incremental;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 162 (T010/FR-009/SC-003, option c): clustering-on NO LONGER forces a full rebuild. With
 * clustering enabled, a single-file safe-owned MODIFY engages the INCREMENTAL path and the clustering
 * step re-runs over the freshly-built incremental snapshot. The incremental {@code cluster-snapshot.json}
 * cluster membership / ids / memberHash MUST equal a full rebuild's, EXCLUDING {@code generationId}
 * (per-run) and EXCLUDING {@code cluster-lineage.json} (a separate, legitimately history-dependent file).
 * A determinism re-run (clustering the same snapshot twice → identical membership) MUST also hold.
 */
class ClusteringEqualityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private List<RetrievalPlugin> plugins() {
        return MultiPluginFixture.plugins();
    }

    private void seedClusteringOn(Path proj) throws IOException {
        MultiPluginFixture.seed(proj);
        // Clustering ON (OpenMRS's default). The fixture writes a profile with the liquibase searchPath
        // (feature 164 logical-name case) — preserve it and ADD clustering so both apply.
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

    /** The membership-comparable view of cluster-snapshot.json: all generationId fields stripped. */
    private JsonNode membershipView(Path proj) throws IOException {
        Path snapshot = IndexingCoordinator.clusterSnapshotPath(proj);
        assertThat(Files.exists(snapshot)).as("cluster-snapshot.json must exist when clustering is on").isTrue();
        JsonNode root = MAPPER.readTree(snapshot.toFile());
        stripGenerationIds(root);
        return root;
    }

    /** Recursively removes every {@code generationId} field (per-run; excluded from the equality, C1). */
    private void stripGenerationIds(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            obj.remove("generationId");
            List<String> names = new ArrayList<>();
            obj.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                stripGenerationIds(obj.get(name));
            }
        } else if (node.isArray()) {
            node.forEach(this::stripGenerationIds);
        }
    }

    @Test
    void clusteringOnIncrementalSnapshotMembershipEqualsFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedClusteringOn(projA);
        IncrementalOracleHarness.indexWithClustering(projA, plugins()); // run 1: full + cache + clusters

        // Modify a safe-owned file (Widget.java) → INCREMENTAL even though clustering is ON (the removed gate).
        MultiPluginFixture.write(projA, "app/src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 7; }
                }
                """);
        IndexingManifest reindex = IncrementalOracleHarness.indexWithClustering(projA, plugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("clustering-on no longer forces a full rebuild — a safe-owned modify is INCREMENTAL")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        JsonNode incrementalMembership = membershipView(projA);

        // Fresh FULL rebuild (clustering on) of the same edited tree.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.indexWithClustering(projB, plugins());
        JsonNode fullMembership = membershipView(projB);

        assertThat(incrementalMembership)
                .as("incremental cluster membership/ids/memberHash equal a full rebuild's (excl. generationId + lineage)")
                .isEqualTo(fullMembership);
    }

    /** Builds projA incrementally (full+cache, then a safe-owned Widget.java modify) and returns its
     *  membership view. The returned workspace has just taken the INCREMENTAL_REINDEX path with clustering. */
    private JsonNode buildIncrementalAndCaptureMembership(Path root) throws IOException {
        seedClusteringOn(root);
        IncrementalOracleHarness.indexWithClustering(root, plugins()); // run 1: full + cache + clusters
        MultiPluginFixture.write(root, "app/src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 7; }
                }
                """);
        IndexingManifest reindex = IncrementalOracleHarness.indexWithClustering(root, plugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("clustering re-run must engage the INCREMENTAL path (the removed gate)")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        return membershipView(root);
    }

    @Test
    void clusteringTheINCREMENTALSnapshotTwiceIsDeterministic(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // FIX-B: prove the INCREMENTAL clustering re-run is itself deterministic (not only full-vs-full).
        // Two independent workspaces each take the incremental path over the SAME edit; their cluster
        // membership (excl. generationId + lineage) MUST be byte-identical — the 159 determinism anchor
        // (sorted-id index + fixed seed) must hold when clustering runs over a freshly-built incremental
        // snapshot, not just a from-scratch full rebuild.
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        JsonNode firstIncremental = buildIncrementalAndCaptureMembership(projA);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        JsonNode secondIncremental = buildIncrementalAndCaptureMembership(projB);

        assertThat(firstIncremental)
                .as("clustering an incrementally-built snapshot twice is deterministic (byte-identical membership)")
                .isEqualTo(secondIncremental);
    }

    @Test
    void clusteringTheSameSnapshotTwiceIsDeterministic(@TempDir Path a, @TempDir Path b) throws IOException {
        // 159 determinism anchor (sorted-id index + fixed seed): a from-scratch full rebuild of the SAME
        // tree in two workspaces yields byte-identical cluster membership (excl. generationId).
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedClusteringOn(projA);
        IncrementalOracleHarness.indexWithClustering(projA, plugins());
        JsonNode first = membershipView(projA);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.indexWithClustering(projB, plugins());
        JsonNode second = membershipView(projB);

        assertThat(first).as("clustering the same snapshot twice is deterministic").isEqualTo(second);
    }
}
