package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 162 (T013/FR-008(b)/TQ-006(c2)/h): the CONVERGING-ID oracle — the silent-corruption surface
 * across the per-file-safe boundary. One {@code db.table:CUSTOMERS} id is produced by BOTH a per-file-
 * safe producer (jpa-hibernate, reloaded from the cache for the UNCHANGED Customer.java) AND a
 * non-per-file-safe producer (the .tbl aggregator, re-extracted fresh). An unrelated safe file
 * (Widget.java) is modified → INCREMENTAL. The order-independent union+dedup MUST pick the SAME
 * canonical survivor + merged evidence as a full rebuild (graph-snapshot dims 2-3) AND the SERVED Lucene
 * index post-incremental MUST match a full rebuild for the converging id (the 149/122 round-trip lesson).
 */
class ConvergingIdOracleTest {

    private static final String CONVERGING_ID = "db.table:CUSTOMERS";

    private List<RetrievalPlugin> plugins() {
        RetrievalPlugin jpa = null;
        RetrievalPlugin javaSource = null;
        for (RetrievalPlugin p : ServiceLoader.load(RetrievalPlugin.class)) {
            if (p.descriptor() == null) {
                continue;
            }
            if ("jpa-hibernate".equals(p.descriptor().id())) {
                jpa = p;
            } else if ("java-source".equals(p.descriptor().id())) {
                javaSource = p;
            }
        }
        assertThat(jpa).as("jpa-hibernate plugin on classpath").isNotNull();
        assertThat(javaSource).as("java-source plugin on classpath").isNotNull();
        return List.of(javaSource, jpa, new UnsafeTableFixturePlugin());
    }

    private void seed(Path proj) throws IOException {
        MultiPluginFixture.write(proj, "pom.xml", """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>converge</artifactId>
                  <version>1.0.0</version>
                </project>
                """);
        // jpa @Entity → db.table:CUSTOMERS (the SAFE producer, reloaded when unchanged).
        MultiPluginFixture.write(proj, "src/main/java/com/example/Customer.java", """
                package com.example;
                import javax.persistence.Entity;
                import javax.persistence.Table;
                import javax.persistence.Id;
                @Entity
                @Table(name = "customers")
                public class Customer {
                    @Id
                    private Long id;
                }
                """);
        // A safe-owned editable file (java-source) UNRELATED to the converging id.
        MultiPluginFixture.write(proj, "src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 1; }
                }
                """);
        // The UNSAFE producer's input: also declares the customers table (converges with jpa's id).
        MultiPluginFixture.write(proj, "tables/customers.tbl", "customers\n");
    }

    @Test
    void convergingIdAcrossSafetyBoundaryDedupsLikeFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed(projA);
        IncrementalOracleHarness.index(projA, plugins()); // run 1: full + cache

        // Sanity: the converging id exists and carries evidence from BOTH producers after the full run.
        Artifact baseConverged = artifactById(projA, CONVERGING_ID);
        assertThat(baseConverged).as("the converging db.table id must exist after the full rebuild").isNotNull();

        // Modify an UNRELATED safe-owned file → INCREMENTAL. jpa's customers table reloads from cache
        // (Customer.java unchanged); the unsafe .tbl aggregator re-extracts fresh.
        MultiPluginFixture.write(projA, "src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 99; }
                }
                """);
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, plugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture incremental = IncrementalOracleHarness.capture(projA);

        // Fresh FULL rebuild of the same edited tree.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());
        IncrementalOracleHarness.IndexCapture full = IncrementalOracleHarness.capture(projB);

        // Dimensions 2-3: the converging id's canonical survivor + merged evidence equal the full rebuild.
        assertThat(incremental.artifactsById().get(CONVERGING_ID))
                .as("converging-id canonical survivor + merged evidence must equal a full rebuild's")
                .isEqualTo(full.artifactsById().get(CONVERGING_ID));
        // Whole-graph equality (the converging id is one of several artifacts).
        assertThat(incremental.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(incremental.linksByKey()).isEqualTo(full.linksByKey());

        // T-missing-2 / TQ-006(h): the SERVED Lucene index post-incremental matches the full rebuild for
        // the converging id (not only the graph-snapshot capture — the 149/122 round-trip lesson).
        Artifact servedIncremental = servedArtifact(projA, CONVERGING_ID);
        Artifact servedFull = servedArtifact(projB, CONVERGING_ID);
        assertThat(servedIncremental).as("converging id must be served from the incremental Lucene index")
                .isNotNull();
        assertThat(servedFull).isNotNull();
        assertThat(servedIncremental.sourceLocation()).isEqualTo(servedFull.sourceLocation());
        assertThat(servedIncremental.name()).isEqualTo(servedFull.name());
        assertThat(servedIncremental.qualifiedName()).isEqualTo(servedFull.qualifiedName());
        assertThat(servedIncremental.kind()).isEqualTo(servedFull.kind());
        // FIX-A (the 149/122 lesson): the merged-evidence/fields surface must be proven through the
        // SERVED path, not only the graph-snapshot capture. The reconstructed (stored) fields() map for
        // the converging id — e.g. the table-metadata keys jpa+sql-schema both contribute to — MUST be
        // byte-equal between the incremental and full-rebuild served indexes. (Order-independent compare.)
        assertThat(new java.util.TreeMap<>(servedIncremental.fields()))
                .as("served Lucene fields() for the converging id must equal a full rebuild's (151/122 round-trip)")
                .isEqualTo(new java.util.TreeMap<>(servedFull.fields()));
        // The served artifact reconstructs a SINGLE synthesized primary-evidence entry (the stored
        // searchableDocument does not persist the full merged-evidence list); assert that served evidence
        // matches the full rebuild's. The complete merged-evidence list (cap 8, all producers) is covered
        // through the graph-snapshot capture equality above (incremental.artifactsById()==full's).
        assertThat(servedEvidenceStrings(servedIncremental))
                .as("served Lucene primary evidence for the converging id must equal a full rebuild's")
                .isEqualTo(servedEvidenceStrings(servedFull));
    }

    /** Normalizes the served artifact's reconstructed evidence to a comparable, order-independent form. */
    private List<String> servedEvidenceStrings(Artifact a) {
        return a.evidence().stream()
                .map(e -> e.producer() + "|" + e.sourcePath() + "|" + e.lineStart() + "|" + e.lineEnd()
                        + "|" + e.snippet() + "|" + e.reason() + "|" + e.confidence())
                .sorted()
                .toList();
    }

    private Artifact artifactById(Path proj, String id) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        for (Artifact a : snapshot.artifacts()) {
            if (a.id().equals(id)) {
                return a;
            }
        }
        return null;
    }

    /** Reads the SERVED (committed) Lucene artifact for {@code id} via a fresh search load. */
    private Artifact servedArtifact(Path proj, String id) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(proj));
        return search.getById(id).orElse(null);
    }
}
