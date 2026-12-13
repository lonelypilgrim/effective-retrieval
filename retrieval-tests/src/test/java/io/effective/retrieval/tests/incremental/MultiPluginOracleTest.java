package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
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
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 162 (T011/T012/FR-004/FR-008/SC-001): the MULTI-PLUGIN full-rebuild oracle — the
 * non-negotiable correctness gate for the per-plugin-partial path. Builds a Maven reactor whose tree
 * activates a producer of EVERY declared-safe plugin (java-source, jpa-hibernate, mybatis, properties,
 * scheduling, tests-junit, web-xml, sql-schema, struts-xml, markdown, javascript, freemarker,
 * spring-security) PLUS the non-per-file-safe plugins (maven, spring-data-jpa). A single-file MODIFY of
 * a safe-owned file (Widget.java) MUST take the {@code INCREMENTAL_REINDEX} path and be byte-equal to a
 * fresh full rebuild on all five oracle dimensions — so a mis-declared plugin (which would drop or
 * corrupt an artifact on the incremental path) fails the oracle here rather than shipping silently.
 */
class MultiPluginOracleTest {

    /** Indexes (run 1 = full + cache), modifies a safe-owned file, re-indexes (run 2), full-rebuilds B. */
    private void assertSafeOwnedModifyEqualsFullRebuild(Path workA, Path workB) throws IOException {
        Path projA = workA.resolve("proj");
        Files.createDirectories(projA);
        MultiPluginFixture.seed(projA);
        List<RetrievalPlugin> plugins = MultiPluginFixture.plugins();
        // The full producer set (incl. the two unsafe plugins) must be present, else this is not the
        // FR-008 multi-plugin oracle.
        assertThat(MultiPluginFixture.resolvableIds())
                .as("every declared-safe + unsafe plugin must be on the test classpath")
                .containsAll(MultiPluginFixture.DECLARED_SAFE_IDS)
                .containsAll(MultiPluginFixture.UNSAFE_IDS);

        IncrementalOracleHarness.index(projA, MultiPluginFixture.plugins()); // run 1: full + cache

        // Modify a java-source-owned file body (Widget.java) — a single-file MODIFY of a safe-owned file.
        MultiPluginFixture.write(projA, "app/src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 42; }
                }
                """);

        IndexingManifest reindex = IncrementalOracleHarness.index(projA, MultiPluginFixture.plugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("a safe-owned single-file modify on a real multi-plugin corpus must engage INCREMENTAL")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);

        // Assert a producer of EVERY declared-safe plugin is present post-incremental (FR-008/SC-002).
        assertThat(producerIds(projA))
                .as("post-incremental snapshot must retain a producer of every declared-safe plugin")
                .containsAll(MultiPluginFixture.DECLARED_SAFE_IDS);

        // Fresh FULL rebuild of the SAME edited tree in a separate workspace (no cache).
        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, MultiPluginFixture.plugins());
        IncrementalOracleHarness.IndexCapture fullCapture = IncrementalOracleHarness.capture(projB);

        assertThat(reindexCapture.artifactsById())
                .as("dimension 1-3 (artifact id set + canonical survivor + sorted evidence)")
                .isEqualTo(fullCapture.artifactsById());
        assertThat(reindexCapture.linksByKey())
                .as("dimension 4-5 (snapshot links + merged link fields, incl. confidence/reason)")
                .isEqualTo(fullCapture.linksByKey());
        assertThat(reindex.generationId()).isNotBlank();
    }

    private TreeSet<String> producerIds(Path proj) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        TreeSet<String> producers = new TreeSet<>();
        for (Artifact a : snapshot.artifacts()) {
            producers.add(a.producer());
        }
        return producers;
    }

    @Test
    void safeOwnedSingleFileModifyTakesIncrementalAndEqualsFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        assertSafeOwnedModifyEqualsFullRebuild(a, b);
    }

    @Test
    void allSafePluginsOnlySingleFileModifyTakesIncrementalAndEqualsFullRebuild(
            @TempDir Path a, @TempDir Path b) throws IOException {
        // FIX-C: make the ALL-SAFE engagement path explicit in the 162 suite. With ONLY the 13
        // declared-safe plugins active (no maven/spring-data-jpa unsafe producers in play), a single-file
        // safe-owned MODIFY must engage INCREMENTAL_REINDEX and be oracle-equal to a full rebuild — i.e.
        // the safe-only union+dedup is correct on its own, not merely inherited from 157's single-plugin
        // FullRebuildOracleTest.
        List<RetrievalPlugin> safeOnly = MultiPluginFixture.safeOnlyPlugins();
        assertThat(safeOnly.stream().map(p -> p.descriptor().id()).toList())
                .as("the safe-only fixture must carry every declared-safe plugin and no unsafe one")
                .containsExactlyElementsOf(MultiPluginFixture.DECLARED_SAFE_IDS)
                .doesNotContainAnyElementsOf(MultiPluginFixture.UNSAFE_IDS);

        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        MultiPluginFixture.seed(projA);
        IncrementalOracleHarness.index(projA, MultiPluginFixture.safeOnlyPlugins()); // run 1: full + cache

        MultiPluginFixture.write(projA, "app/src/main/java/com/example/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 84; }
                }
                """);
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, MultiPluginFixture.safeOnlyPlugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("an all-safe single-file modify must engage INCREMENTAL (every active plugin is per-file-safe)")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, MultiPluginFixture.safeOnlyPlugins());
        IncrementalOracleHarness.IndexCapture fullCapture = IncrementalOracleHarness.capture(projB);

        assertThat(reindexCapture.artifactsById())
                .as("all-safe incremental dimension 1-3 must equal a full rebuild")
                .isEqualTo(fullCapture.artifactsById());
        assertThat(reindexCapture.linksByKey())
                .as("all-safe incremental dimension 4-5 must equal a full rebuild")
                .isEqualTo(fullCapture.linksByKey());
    }

    @Test
    void everyDeclaredSafePluginHasAProducerInTheFixture(@TempDir Path work) throws IOException {
        // SC-002: the oracle fixture exercises a producer of every declared plugin (a full rebuild here).
        Path proj = work.resolve("proj");
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        IncrementalOracleHarness.index(proj, MultiPluginFixture.plugins());
        assertThat(producerIds(proj))
                .as("the full-rebuild oracle fixture must produce ≥1 artifact for every declared-safe plugin")
                .containsAll(MultiPluginFixture.DECLARED_SAFE_IDS);
    }
}
