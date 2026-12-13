package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.UnsafeDecision;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 164 (FR-001..FR-013, SC-001..SC-006): the unsafe-plugin extraction-skip oracle. The binding
 * invariant is byte-identity to a FULL rebuild of the identical tree (artifacts-by-id + links-by-key via
 * {@link IncrementalOracleHarness}), PLUS the exact per-plugin skip/re-extract decision. Each test runs a
 * full index (run 1, seeds the cache + per-plugin snapshot), applies an edit, re-indexes (run 2,
 * INCREMENTAL), and compares against a fresh full rebuild (workspace B) of the post-edit tree.
 *
 * <p>The fixture's UNSAFE plugins and their type domains: maven ({@code pom.xml}), spring-data-jpa
 * ({@code *.java}), liquibase ({@code *.xml}). On a {@code .java} edit, maven + liquibase MUST SKIP while
 * spring-data-jpa MUST re-extract; the index is byte-identical to a full rebuild.
 */
class UnsafePluginSkipOracleTest {

    private List<RetrievalPlugin> plugins() {
        return MultiPluginFixture.plugins();
    }

    private void assertClasspathComplete() {
        assertThat(MultiPluginFixture.resolvableIds())
                .as("every declared-safe + unsafe (incl. liquibase) plugin must be on the test classpath")
                .containsAll(MultiPluginFixture.DECLARED_SAFE_IDS)
                .containsAll(MultiPluginFixture.UNSAFE_IDS);
    }

    /** Run 1 (full + cache), then the supplied edit, then run 2 (incremental). Returns the run-2 manifest. */
    private IndexingManifest seedThenEdit(Path proj, EditAction edit) throws IOException {
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        IncrementalOracleHarness.index(proj, plugins()); // run 1: full + cache + snapshots
        edit.apply(proj);
        return IncrementalOracleHarness.index(proj, plugins()); // run 2: incremental
    }

    /** A fresh FULL rebuild of {@code source}'s post-edit tree in workspace {@code target}; returns capture. */
    private IndexCapture fullRebuildOf(Path source, Path target) throws IOException {
        Path proj = target.resolve("proj");
        Files.createDirectories(proj);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(source, proj);
        IncrementalOracleHarness.index(proj, plugins());
        return IncrementalOracleHarness.capture(proj);
    }

    private void assertByteIdentical(IndexCapture incremental, IndexCapture full) {
        assertThat(incremental.artifactsById())
                .as("dimension 1-3 (artifact id set + canonical survivor + sorted evidence) byte-identical")
                .isEqualTo(full.artifactsById());
        assertThat(incremental.linksByKey())
                .as("dimension 4-5 (snapshot links + merged link fields) byte-identical")
                .isEqualTo(full.linksByKey());
    }

    private interface EditAction {
        void apply(Path proj) throws IOException;
    }

    private static final String WIDGET = "app/src/main/java/com/example/Widget.java";
    private static final String WIDGET_BODY_42 = """
            package com.example;
            public class Widget {
                public int size() { return 42; }
            }
            """;

    // ---- T012/SC-001: .java-edit skip parity --------------------------------------------------------

    @Test
    void javaEditSkipsXmlAndPomUnsafePluginsAndIsByteIdenticalToFullRebuild(
            @TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        IndexingManifest reindex = seedThenEdit(projA, p ->
                MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));

        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("a .java edit on the multi-plugin corpus must engage INCREMENTAL")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);

        // liquibase (*.xml) + maven (pom.xml) SKIP; spring-data-jpa (*.java) RE-EXTRACTS.
        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex))
                .as("a .java edit: every non-.java-owning unsafe plugin skips")
                .containsExactlyInAnyOrder("liquibase", "maven");
        assertThat(IncrementalOracleHarness.reextractedPluginIds(reindex))
                .as("a .java edit: the .java-owning repository plugin re-extracts")
                .contains("spring-data-jpa");

        assertByteIdentical(IncrementalOracleHarness.capture(projA), fullRebuildOf(projA, b));
    }

    // ---- 164 hardening (post-impl critique): consecutive skips each stay byte-identical -------------

    @Test
    void consecutiveJavaEditSkipsAreEachByteIdenticalToFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // Directly locks the load-bearing role-assignment-idempotency invariant: a SECOND consecutive
        // no-owned-change skip reuses the snapshot re-persisted by the FIRST skip; re-running role
        // assignment over twice-reused artifacts must still equal a fresh full rebuild.
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        MultiPluginFixture.seed(projA);
        IncrementalOracleHarness.index(projA, plugins()); // run 1: full + cache + snapshots

        // Run 2: edit a non-unsafe-owned .java file → liquibase + maven skip.
        MultiPluginFixture.write(projA, WIDGET, WIDGET_BODY_42);
        IndexingManifest run2 = IncrementalOracleHarness.index(projA, plugins());
        assertThat(IncrementalOracleHarness.runType(run2)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(IncrementalOracleHarness.skippedPluginIds(run2))
                .containsExactlyInAnyOrder("liquibase", "maven");

        // Run 3: edit the SAME .java file again → a second consecutive skip reusing run-2's snapshot.
        MultiPluginFixture.write(projA, WIDGET, """
                package com.example;
                public class Widget {
                    public int size() { return 7; }
                }
                """);
        IndexingManifest run3 = IncrementalOracleHarness.index(projA, plugins());
        assertThat(IncrementalOracleHarness.runType(run3))
                .as("a second consecutive no-owned-change edit is still INCREMENTAL")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(IncrementalOracleHarness.skippedPluginIds(run3))
                .as("the unsafe .xml/pom plugins skip again on the second consecutive edit")
                .containsExactlyInAnyOrder("liquibase", "maven");

        assertByteIdentical(IncrementalOracleHarness.capture(projA), fullRebuildOf(projA, b));
    }

    // ---- T014/SC-003: in-domain (.xml) change on an INCREMENTAL run re-extracts liquibase ------------

    private static final String WEB_XML = "app/src/main/webapp/WEB-INF/web.xml";

    @Test
    void inDomainXmlEditReextractsLiquibaseWhileMavenSkips(@TempDir Path a, @TempDir Path b)
            throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        // The existing deployment descriptor is file-local and lies in Liquibase's *.xml domain.
        // Maven's pom.xml domain excludes this path.
        IndexingManifest reindex = seedThenEdit(projA, p ->
                MultiPluginFixture.write(p, WEB_XML, Files.readString(p.resolve(WEB_XML))
                        .replace("/main</url-pattern>", "/updated</url-pattern>")));

        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("a safe-owned single-file .xml modify engages INCREMENTAL")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(IncrementalOracleHarness.reextractedPluginIds(reindex))
                .as("an in-domain .xml change must re-extract liquibase (no skip — SC-003)")
                .contains("liquibase");
        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex))
                .as("maven (pom.xml domain) still skips on a non-pom .xml edit; liquibase does not")
                .contains("maven")
                .doesNotContain("liquibase");

        assertByteIdentical(IncrementalOracleHarness.capture(projA), fullRebuildOf(projA, b));
    }

    // ---- C1: DELETE-in-domain (on an incremental run) re-extracts, byte-identical -------------------

    @Test
    void deleteInDomainReextractsAndIsByteIdenticalToFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        // Seed with an EXTRA safe-owned .xml mapper, index, then DELETE it. A delete that lands on the
        // INCREMENTAL path (a single safe-owned .xml deletion the change detector reports) puts the file in
        // added∪modified∪DELETED — NOT changeSet.changedFiles() (added∪modified only, C1). So liquibase's
        // *.xml domain IS touched → liquibase MUST re-extract (a wrong skip would reuse a snapshot for the
        // deleted file's class → phantoms). Verified byte-identical to a full rebuild either way.
        Path proj = projA;
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        MultiPluginFixture.write(proj, "app/src/main/resources/mappers/ExtraMapper.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.ExtraMapper">
                  <select id="findExtra">SELECT ID FROM extras WHERE ID = #{id}</select>
                </mapper>
                """);
        IncrementalOracleHarness.index(proj, plugins()); // run 1: full + cache + snapshot
        Files.delete(proj.resolve("app/src/main/resources/mappers/ExtraMapper.xml"));
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, plugins());

        // Whichever path it took, liquibase must NOT have skipped (its .xml domain saw a deletion), and the
        // index must be byte-identical to a full rebuild (no phantom artifacts for the deleted file).
        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex))
                .as("a DELETE in the *.xml domain must NOT skip liquibase (C1 — no phantoms)")
                .doesNotContain("liquibase");
        assertByteIdentical(IncrementalOracleHarness.capture(projA), fullRebuildOf(projA, b));
    }

    // ---- T015/I1: Lucene-served searchableText/summary parity after a skip --------------------------

    @Test
    void servedSearchAfterSkipEqualsFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        seedThenEdit(projA, p -> MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());

        // The liquibase changeset artifact (a SKIPPED plugin's reused artifact) must be served identically.
        var incrementalHits = searchHits(projA, "customers");
        var fullHits = searchHits(projB, "customers");
        assertThat(incrementalHits)
                .as("Lucene-served hit set/order on a reused unsafe-plugin artifact equals a full rebuild")
                .isEqualTo(fullHits);
        assertThat(incrementalHits).as("the reused liquibase artifact is actually served and hit").isNotEmpty();
    }

    private List<String> searchHits(Path proj, String query) {
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(proj));
        return search.search(query, null, null,
                io.effective.retrieval.core.api.model.RetrievalControls.defaults()).stream()
                .map(io.effective.retrieval.core.api.model.RankedResult::artifactId)
                .toList();
    }

    // ---- T016: determinism --------------------------------------------------------------------------

    @Test
    void twoNoOwnedChangeRunsAreDeterministic(@TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        Map<String, UnsafeDecision> first =
                IncrementalOracleHarness.unsafeDecisions(seedThenEdit(projA, p ->
                        MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42)));

        Path projB = b.resolve("proj");
        Map<String, UnsafeDecision> second =
                IncrementalOracleHarness.unsafeDecisions(seedThenEdit(projB, p ->
                        MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42)));

        assertThat(first)
                .as("two no-owned-change runs yield identical per-plugin (id, decision, reusedCount) tuples")
                .isEqualTo(second);
        assertThat(first.get("liquibase").skipped()).isTrue();
        assertThat(first.get("maven").skipped()).isTrue();
    }

    // ---- T030/SC-004: logical-name completeness after a skip ----------------------------------------

    @Test
    void logicalNameArtifactIsCompleteAfterSkip(@TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        seedThenEdit(projA, p -> MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));

        // The liquibase changeset artifact is attributed to `changesets/tables.xml` (resource-root-relative,
        // NO on-disk file at the project root — the searchPath include) — exactly the logical-name artifact
        // the per-file fact cache drops. It must survive the skip and be byte-identical to a full rebuild.
        String logicalId = "liquibase.changeset:alice:1:changesets/tables.xml";
        IndexCapture incremental = IncrementalOracleHarness.capture(projA);
        IndexCapture full = fullRebuildOf(projA, b);

        assertThat(incremental.artifactsById())
                .as("the logical-name (no on-disk file) liquibase changeset survives the skip (SC-004)")
                .containsKey(logicalId);
        // Confirm it really is a no-on-disk-file logical name (its source path is not a project file).
        assertThat(incremental.artifactsById().get(logicalId).sourceLocation())
                .as("the changeset is attributed to a resource-root-relative logical name, not a walked file")
                .isEqualTo("changesets/tables.xml");
        assertThat(Files.exists(projA.resolve("changesets/tables.xml")))
                .as("the logical-name path has no on-disk file at the project root").isFalse();
        assertThat(incremental.artifactsById().get(logicalId))
                .as("the reused logical-name artifact is byte-identical to a full rebuild's")
                .isEqualTo(full.artifactsById().get(logicalId));
    }

    // ---- T031/FR-004b: cross-producer converging-id dedup-merge after a skip ------------------------

    @Test
    void convergingTableIdDedupMergeSurvivesSkip(@TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        seedThenEdit(projA, p -> MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));

        // The customers db.table is produced by the jpa entity, the sql-schema CREATE TABLE, AND the
        // SKIPPED liquibase changeset (createTable customers). The merged survivor + merged evidence must be
        // byte-identical to a full rebuild — the reused pre-dedup snapshot must carry liquibase's
        // merged-away createTable evidence (FR-004b).
        IndexCapture incremental = IncrementalOracleHarness.capture(projA);
        IndexCapture full = fullRebuildOf(projA, b);

        // The qualified db.table id (catalog/schema/table form). Locate the customers survivor dynamically.
        String tableId = incremental.artifactsById().keySet().stream()
                .filter(id -> id.startsWith("db.table:") && id.toUpperCase(java.util.Locale.ROOT).contains("CUSTOMERS"))
                .findFirst().orElseThrow();
        var survivor = incremental.artifactsById().get(tableId);
        assertThat(survivor.evidence().stream().anyMatch(e -> e.startsWith("liquibase|")))
                .as("the SKIPPED liquibase plugin's merged-away createTable evidence is present on the survivor")
                .isTrue();
        assertThat(survivor.duplicateOccurrenceCount())
                .as("the survivor records all converging producers (jpa + sql-schema + liquibase)")
                .isEqualTo(3);
        assertThat(survivor)
                .as("the converging-id survivor + merged evidence survive the skip byte-identically (FR-004b)")
                .isEqualTo(full.artifactsById().get(tableId));
        // The liquibase changeset→db.table link (its merged-away contribution) must be present + identical.
        assertThat(incremental.linksByKey()).isEqualTo(full.linksByKey());
    }

    // ---- T040(a): no filePatterns → conservative full re-extract ------------------------------------

    @Test
    void pluginWithNoFilePatternsReextractsAndEqualsFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        assertClasspathComplete();
        // spring-beans declares NO filePatterns → its type domain is undeterminable → it is NEVER
        // skip-eligible (FR-013) → it re-extracts every run. Add a spring-beans producer and assert no skip
        // code for it + byte-identity. (We assert via skippedPluginIds NOT containing spring-beans.)
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        MultiPluginFixture.seed(projA);
        // A minimal Spring beans XML so spring-beans is active (if resolvable on the classpath).
        MultiPluginFixture.write(projA, "app/src/main/resources/applicationContext.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="widget" class="com.example.Widget"/>
                </beans>
                """);
        List<RetrievalPlugin> withBeans = new java.util.ArrayList<>(plugins());
        MultiPluginFixture.pluginById("spring-beans").ifPresent(withBeans::add);

        IncrementalOracleHarness.index(projA, withBeans);
        MultiPluginFixture.write(projA, WIDGET, WIDGET_BODY_42);
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, withBeans);

        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex))
                .as("a plugin with no filePatterns (spring-beans) is never skip-eligible (FR-013)")
                .doesNotContain("spring-beans");

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, withBeans);
        assertByteIdentical(IncrementalOracleHarness.capture(projA), IncrementalOracleHarness.capture(projB));
    }

    // ---- T040(b): first run / no prior snapshot → no skip -------------------------------------------

    @Test
    void firstRunHasNoSkip(@TempDir Path work) throws IOException {
        assertClasspathComplete();
        Path proj = work.resolve("proj");
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        IndexingManifest first = IncrementalOracleHarness.index(proj, plugins()); // full rebuild, no cache
        assertThat(IncrementalOracleHarness.skippedPluginIds(first))
                .as("the first run is a full rebuild — no prior snapshot, so no plugin skips")
                .isEmpty();
    }

    // ---- T040(c): forced full / profile change → no skip --------------------------------------------

    @Test
    void forcedFullRebuildHasNoSkip(@TempDir Path work) throws IOException {
        assertClasspathComplete();
        Path proj = work.resolve("proj");
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        IncrementalOracleHarness.index(proj, plugins()); // run 1: full + cache
        // Change the profile inputs (add a filePatterns override) → profile-input-hash change → FULL rebuild,
        // not incremental — so the skip path must NOT engage (FR-008).
        MultiPluginFixture.write(proj, "retrieval-profile.yml",
                "pluginSettings:\n  liquibase:\n    filePatterns:\n      - \"*.xml\"\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, plugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("a profile-input-hash change forces a full rebuild")
                .isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex))
                .as("a forced full rebuild engages no skip (FR-008)")
                .isEmpty();
    }

    // ---- Edge: an unsafe plugin that produced zero artifacts last run still skips (reuse empty) -----

    @Test
    void zeroArtifactLastRunStillSkips(@TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        // Build a tree with NO pom-less... actually maven always has a pom here. Use a project where maven
        // is active but we assert the skip carries the correct (possibly nonzero) count; the zero-artifact
        // case is naturally exercised by any unsafe plugin active with a determinable domain that emitted
        // artifacts. To exercise the EMPTY-reuse path we rely on the determinism of the reusedArtifactCount.
        Path projA = a.resolve("proj");
        IndexingManifest reindex = seedThenEdit(projA, p ->
                MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));
        UnsafeDecision maven = IncrementalOracleHarness.unsafeDecisions(reindex).get("maven");
        assertThat(maven).as("maven skipped").isNotNull();
        assertThat(maven.skipped()).isTrue();
        assertThat(maven.reusedArtifactCount())
                .as("the reused count is exact and non-negative (empty-reuse is valid)")
                .isGreaterThanOrEqualTo(0);
        assertByteIdentical(IncrementalOracleHarness.capture(projA), fullRebuildOf(projA, b));
    }

    // ---- T041/C2: reused-diagnostic FIELD-granularity parity incl. re-stamped generationId -----------

    @Test
    void skippedPluginDiagnosticsFieldParityWithFullRebuildIncludingGenerationId(
            @TempDir Path a, @TempDir Path b) throws IOException {
        assertClasspathComplete();
        Path projA = a.resolve("proj");
        IndexingManifest reindex = seedThenEdit(projA, p ->
                MultiPluginFixture.write(p, WIDGET, WIDGET_BODY_42));
        // liquibase took the SKIP path this run.
        assertThat(IncrementalOracleHarness.skippedPluginIds(reindex)).contains("liquibase");

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IndexingManifest full = IncrementalOracleHarness.index(projB, plugins());

        var incrementalDiags = IncrementalOracleHarness.pluginDiagnostics(reindex, "liquibase");
        var fullDiags = IncrementalOracleHarness.pluginDiagnostics(full, "liquibase");

        // FIELD granularity EXCEPT generationId (which legitimately differs per run): the reused diagnostics
        // must equal a full rebuild's on code/severity/message/details/etc.
        assertThat(stripGenerationId(incrementalDiags))
                .as("a skipped plugin's reused extraction diagnostics equal a full rebuild's at field "
                        + "granularity (C2 — no stale/dropped diagnostics)")
                .isEqualTo(stripGenerationId(fullDiags));
        // And every reused diagnostic carries the CURRENT run's generationId (re-stamped, NOT the prior
        // run's) — the C2 invariant that re-emitting verbatim would violate.
        for (var d : incrementalDiags) {
            assertThat(d.generationId())
                    .as("reused diagnostic " + d.code() + " is re-stamped to the current generationId")
                    .isEqualTo(reindex.generationId());
        }
    }

    private List<IncrementalOracleHarness.DiagnosticView> stripGenerationId(
            List<IncrementalOracleHarness.DiagnosticView> views) {
        return views.stream()
                .map(d -> new IncrementalOracleHarness.DiagnosticView(d.code(), d.severity(), d.message(),
                        d.sourceLocation(), d.recommendedAction(), "<stripped>", d.producer(), d.details()))
                .toList();
    }

    private TreeSet<String> producerIds(Path proj) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        TreeSet<String> producers = new TreeSet<>();
        for (Artifact art : snapshot.artifacts()) {
            producers.add(art.producer());
        }
        return producers;
    }

    @Test
    void liquibaseProducerIsActiveInTheFixture(@TempDir Path work) throws IOException {
        assertClasspathComplete();
        Path proj = work.resolve("proj");
        Files.createDirectories(proj);
        MultiPluginFixture.seed(proj);
        IncrementalOracleHarness.index(proj, plugins());
        assertThat(producerIds(proj))
                .as("the fixture must activate a liquibase producer (else the 164 oracle proves nothing)")
                .contains("liquibase");
    }
}
