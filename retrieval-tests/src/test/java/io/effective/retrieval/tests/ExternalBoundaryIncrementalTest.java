package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Features 348 and 499 — what an incremental re-index does to a cross-file aggregate node.
 *
 * <p>Since feature 499, {@code external.java.type} is a declared cross-file aggregate: the java-source
 * pass emits one contribution per (FQN, referencing file), the fact cache keeps each file's own
 * contribution, and the platform assembles the contributions of the run's raw union into one record.
 * An incremental run's raw union holds exactly the contributions a full index produces, so every
 * single-file modify gives the record, its evidence and its edges a forced rebuild gives. Each case
 * here asserts the run really took the incremental path and then asserts that equality; there are no
 * residuals left to state.
 *
 * <p>The fixture has an owning file ({@code Alpha}, which sorts first and so holds the record's first
 * evidence entry), non-owning files ({@code Beta}, {@code Gamma}), and a holder with enough members
 * ({@code Big}) to put the record over the evidence cap, so the owner/non-owner split and the cap
 * boundary are both exercised (TQ-002).
 *
 * <p>An add or a delete is not on the incremental fast path; those cases assert the fallback, so a
 * later broadening of the fast path re-opens them visibly. The FR-012a hazard tests are kept.
 */
class ExternalBoundaryIncrementalTest {

    private static final String BOUNDARY = "external.java.type:org.vendor.api.Ext";
    private static final String MERGED = "index.duplicate_artifact_merged";
    private static final String JAVA = "src/main/java/com/acme/";

    @TempDir
    Path tmp;

    private Path projectRoot;
    private int freshRuns;

    @BeforeEach
    void roots() throws Exception {
        projectRoot = Files.createDirectories(tmp.resolve("project"));
    }

    private static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private IndexingManifest index() {
        return IncrementalOracleHarness.index(projectRoot, plugins());
    }

    private static GraphSnapshot snapshot(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static List<String> boundaryIds(Path root) {
        return StreamSupport.stream(snapshot(root).artifacts().spliterator(), false)
                .filter(a -> "external.java.type".equals(a.kind()))
                .map(Artifact::id).sorted().toList();
    }

    private static List<String> edgesInto(Path root, String targetId) {
        GraphSnapshot snapshot = snapshot(root);
        return StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .flatMap(a -> StreamSupport.stream(snapshot.linksFrom(a.id()).spliterator(), false))
                .filter(link -> targetId.equals(link.targetId()))
                .map(link -> link.type() + " " + link.sourceId()).sorted().toList();
    }

    private static Optional<Artifact> record(Path root) {
        return StreamSupport.stream(snapshot(root).artifacts().spliterator(), false)
                .filter(a -> BOUNDARY.equals(a.id())).findFirst();
    }

    private static List<String> evidencePaths(Path root) {
        return record(root).orElseThrow().evidence().stream().map(e -> e.sourcePath()).toList();
    }

    private void writeHolder(String name) throws Exception {
        write(JAVA + name + ".java",
                "package com.acme;\n"
                        + "import org.vendor.api.Ext;\n"
                        + "public class " + name + " {\n"
                        + "  private Ext held;\n"
                        + "}\n");
    }

    /** Edits a holder while KEEPING its reference: the field moves down a line and a member is added. */
    private void editKeepingReference(String name) throws Exception {
        write(JAVA + name + ".java",
                "package com.acme;\n"
                        + "import org.vendor.api.Ext;\n"
                        + "public class " + name + " {\n"
                        + "  public void added() {}\n"
                        + "  private Ext held;\n"
                        + "}\n");
    }

    private void dropReference(String name) throws Exception {
        write(JAVA + name + ".java", "package com.acme;\npublic class " + name + " {}\n");
    }

    /** A holder with nine Ext members: on its own more sites than the evidence cap keeps. */
    private void writeBig() throws Exception {
        StringBuilder body = new StringBuilder("package com.acme;\nimport org.vendor.api.Ext;\npublic class Big {\n");
        for (int i = 1; i <= 9; i++) {
            body.append("  private Ext f").append(i).append(";\n");
        }
        write(JAVA + "Big.java", body.append("}\n").toString());
    }

    /** Owner Alpha, non-owners Beta and Gamma, and Big, which takes the record over the cap. */
    private void writeFixture() throws Exception {
        writeHolder("Alpha");
        writeHolder("Beta");
        writeBig();
        writeHolder("Gamma");
    }

    // ---- the incremental-versus-full oracle -------------------------------------------------------

    private record Outcome(IndexingManifest manifest, IndexCapture capture, Optional<Artifact> record,
            Map<String, Integer> javaArtifactCounts, Map<String, Object> roleUnknownDetails) {
    }

    private static Outcome outcome(Path root, IndexingManifest manifest) {
        Map<String, Integer> counts = new TreeMap<>(manifest.pluginStatuses().stream()
                .collect(Collectors.toMap(PluginStatus::pluginId, PluginStatus::artifactCount)));
        Map<String, Object> unknown = new TreeMap<>();
        for (Diagnostic d : manifest.diagnostics()) {
            if (RoleClassificationDiagnosticCodes.UNKNOWN.equals(d.code())) {
                unknown.put(d.details().get("producer") + "|" + d.details().get("category"),
                        List.of(d.details().get("count"), d.details().get("sampleIds")));
            }
        }
        return new Outcome(manifest, IncrementalOracleHarness.capture(root), record(root), counts, unknown);
    }

    /** A forced rebuild of a COPY of the current tree: the reference every incremental run must equal. */
    private Outcome fresh() throws Exception {
        Path freshRoot = tmp.resolve("fresh-" + ++freshRuns);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projectRoot, freshRoot);
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(freshRoot, true);
        return outcome(freshRoot, manifest);
    }

    /** Runs the edited tree incrementally, asserts the fast path, and asserts equality with a rebuild. */
    private Outcome assertIncrementalEqualsFresh() throws Exception {
        IndexingManifest manifest = index();
        assertThat(IncrementalOracleHarness.runType(manifest))
                .describedAs("a single-file modify must take the incremental fast path, or the comparison "
                        + "below is full-versus-full and proves nothing")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(manifest.diagnostics())
                .describedAs("a declared aggregate is assembled silently")
                .noneMatch(d -> MERGED.equals(d.code()) && d.message().contains(BOUNDARY));
        Outcome incremental = outcome(projectRoot, manifest);
        Outcome fresh = fresh();

        assertThat(incremental.capture().artifactsById()).isEqualTo(fresh.capture().artifactsById());
        assertThat(incremental.capture().linksByKey()).isEqualTo(fresh.capture().linksByKey());
        // The capture compares evidence as a sorted multiset without precision; the record itself is
        // compared exactly, in order, generation id aside.
        assertThat(incremental.record().map(Artifact::evidence)).isEqualTo(fresh.record().map(Artifact::evidence));
        assertThat(incremental.record().map(Artifact::fields)).isEqualTo(fresh.record().map(Artifact::fields));
        // FR-012: the counts an incremental run reports equal the rebuild's.
        assertThat(incremental.javaArtifactCounts()).isEqualTo(fresh.javaArtifactCounts());
        assertThat(incremental.roleUnknownDetails()).isEqualTo(fresh.roleUnknownDetails());
        assertThat(incremental.manifest().kindCounts()).isEqualTo(fresh.manifest().kindCounts());
        return incremental;
    }

    private void assertFallsBackAsAnUnsupportedEdit(IndexingManifest manifest) {
        assertThat(IncrementalOracleHarness.runType(manifest)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(manifest)).isEqualTo("unsupported_edit_class");
    }

    // ---- FR-007: every single-file modify equals a forced rebuild ----------------------------------

    @Test
    void theFixtureIsOverTheCapAndAlphaOwnsTheFirstEntry() throws Exception {
        writeFixture();
        index();
        List<String> paths = evidencePaths(projectRoot);
        assertThat(paths).hasSize(8);
        assertThat(paths.getFirst()).isEqualTo(JAVA + "Alpha.java");
        // Alpha, Beta, then Big fills the rest of the cap; Gamma is past it.
        assertThat(paths).containsExactly(JAVA + "Alpha.java", JAVA + "Beta.java", JAVA + "Big.java",
                JAVA + "Big.java", JAVA + "Big.java", JAVA + "Big.java", JAVA + "Big.java", JAVA + "Big.java");
        assertThat(edgesInto(projectRoot, BOUNDARY)).containsExactly(
                "exits_repository java.class:com.acme.Alpha", "exits_repository java.class:com.acme.Beta",
                "exits_repository java.class:com.acme.Big", "exits_repository java.class:com.acme.Gamma");
    }

    @Test
    void caseC_editingANonOwningFileThatKeepsItsReferenceEqualsARebuild() throws Exception {
        writeFixture();
        index();
        editKeepingReference("Beta");

        Outcome incremental = assertIncrementalEqualsFresh();
        // Master duplicated Beta's site and stamped an occurrence count.
        assertThat(incremental.record().orElseThrow().fields()).doesNotContainKey("duplicateOccurrenceCount");
        assertThat(evidencePaths(projectRoot)).filteredOn((JAVA + "Beta.java")::equals).hasSize(1);
    }

    @Test
    void caseA_editingTheOwningFileThatKeepsItsReferenceEqualsARebuild() throws Exception {
        writeFixture();
        index();
        editKeepingReference("Alpha");

        assertIncrementalEqualsFresh();
        // Master narrowed the evidence to Alpha alone.
        assertThat(evidencePaths(projectRoot)).contains(JAVA + "Beta.java", JAVA + "Big.java");
    }

    @Test
    void caseC2_theOwningFileDroppingItsReferenceEqualsARebuild() throws Exception {
        writeFixture();
        index();
        dropReference("Alpha");

        assertIncrementalEqualsFresh();
        // Master lost the record and every edge into it.
        assertThat(boundaryIds(projectRoot)).containsExactly(BOUNDARY);
        assertThat(edgesInto(projectRoot, BOUNDARY)).containsExactly(
                "exits_repository java.class:com.acme.Beta", "exits_repository java.class:com.acme.Big",
                "exits_repository java.class:com.acme.Gamma");
    }

    @Test
    void caseC3_aNonOwningFileDroppingItsReferenceEqualsARebuild() throws Exception {
        // Under the cap, so the dropped site is one master's owner entry actually cached (with Big in
        // the tree Gamma's site is past the cap and master's stale entry would not show).
        writeHolder("Alpha");
        writeHolder("Beta");
        writeHolder("Gamma");
        index();
        assertThat(evidencePaths(projectRoot)).contains(JAVA + "Gamma.java");
        dropReference("Gamma");

        assertIncrementalEqualsFresh();
        // Master kept Gamma's site in the owner's reloaded record.
        assertThat(evidencePaths(projectRoot)).containsExactly(JAVA + "Alpha.java", JAVA + "Beta.java");
        assertThat(edgesInto(projectRoot, BOUNDARY)).doesNotContain("exits_repository java.class:com.acme.Gamma");
    }

    @Test
    void aCapBoundaryDropRefillsTheFreedSlotFromTheNextSite() throws Exception {
        writeFixture();
        index();
        // Beta holds a slot inside the cap; dropping it must admit Big's seventh site, which no cached
        // record of master's shape could hold.
        dropReference("Beta");

        assertIncrementalEqualsFresh();
        assertThat(evidencePaths(projectRoot)).doesNotContain(JAVA + "Beta.java")
                .filteredOn((JAVA + "Big.java")::equals).hasSize(7);
    }

    @Test
    void droppingTheLastReferenceRemovesTheRecordAsARebuildDoes() throws Exception {
        writeHolder("Only");
        index();
        assertThat(boundaryIds(projectRoot)).containsExactly(BOUNDARY);
        dropReference("Only");

        assertIncrementalEqualsFresh();
        assertThat(boundaryIds(projectRoot)).isEmpty();
        assertThat(edgesInto(projectRoot, BOUNDARY)).isEmpty();
    }

    @Test
    void twoSuccessiveEditsStayEqualToARebuild() throws Exception {
        writeFixture();
        index();
        editKeepingReference("Gamma");
        assertIncrementalEqualsFresh();
        // The second run reloads Gamma's contribution from the cache the first incremental run wrote.
        editKeepingReference("Alpha");
        assertIncrementalEqualsFresh();
    }

    // ---- adds and deletes fall back (asserted, so a broadened fast path re-opens them) -------------

    @Test
    void addingAReferencingFileFallsBackToAFullRebuild() throws Exception {
        writeFixture();
        index();
        writeHolder("Delta");

        assertFallsBackAsAnUnsupportedEdit(index());
        assertThat(edgesInto(projectRoot, BOUNDARY)).contains("exits_repository java.class:com.acme.Delta");
    }

    @Test
    void addingAnInTreeDeclarationOfTheTypeFallsBackAndRemovesThePlaceholder() throws Exception {
        writeHolder("One");
        index();
        assertThat(boundaryIds(projectRoot)).containsExactly(BOUNDARY);

        // FR-015(d): the type arrives in a file of its own; the holder is not touched.
        write("src/main/java/org/vendor/api/Ext.java", "package org.vendor.api;\npublic interface Ext {}\n");
        assertFallsBackAsAnUnsupportedEdit(index());
        assertThat(boundaryIds(projectRoot))
                .describedAs("the union rule removes the placeholder: this repository now declares it")
                .isEmpty();
        assertThat(edgesInto(projectRoot, BOUNDARY)).isEmpty();
    }

    @Test
    void deletingTheInTreeDeclarationFallsBackAndRestoresTheRecord() throws Exception {
        write("src/main/java/org/vendor/api/Ext.java", "package org.vendor.api;\npublic interface Ext {}\n");
        writeHolder("One");
        index();
        assertThat(boundaryIds(projectRoot)).isEmpty();

        Files.delete(projectRoot.resolve("src/main/java/org/vendor/api/Ext.java"));
        assertFallsBackAsAnUnsupportedEdit(index());
        assertThat(boundaryIds(projectRoot)).containsExactly(BOUNDARY);
        assertThat(edgesInto(projectRoot, BOUNDARY)).containsExactly("exits_repository java.class:com.acme.One");
    }

    // ---- FR-012a: the hazard 348 closed ------------------------------------------------------------

    @Test
    void editingAFileThatImportsAnInTreeTypeDeclaredElsewhereMintsNoBoundaryRecord() throws Exception {
        write("src/main/java/com/other/Away.java", "package com.other;\npublic interface Away {}\n");
        write(JAVA + "Client.java",
                "package com.acme;\n"
                        + "import com.other.Away;\n"
                        + "public class Client implements Away {}\n");
        index();
        assertThat(boundaryIds(projectRoot)).isEmpty();

        // Touch ONLY the importing file. The pass now sees one file; `com.other.Away` is not in it.
        write(JAVA + "Client.java",
                "package com.acme;\n"
                        + "import com.other.Away;\n"
                        + "public class Client implements Away {\n"
                        + "  public void added() {}\n"
                        + "}\n");
        assertIncrementalEqualsFresh();

        assertThat(boundaryIds(projectRoot))
                .describedAs("judging externality from the changed-file subset would mint a boundary "
                        + "record for ordinary in-tree code")
                .isEmpty();
        // Feature 492 (T051, R10 expected drift): the supertype site is also a references_type link by default.
        assertThat(edgesInto(projectRoot, "java.interface:com.other.Away"))
                .containsExactly("implements java.class:com.acme.Client", "references_type java.class:com.acme.Client");
    }
}
