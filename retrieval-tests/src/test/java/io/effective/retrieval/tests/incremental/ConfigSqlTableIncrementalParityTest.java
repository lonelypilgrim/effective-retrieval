package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 355 (ROADMAP #217), end to end. An incremental re-index used to silently destroy every
 * {@code db.table} derived from SQL held in configuration values, and every link into it — because
 * the reload filtered cached artifacts on {@code Artifact.producer()} against a set of PLUGIN ids,
 * and a plugin may mint under a producer id that is not its own.
 *
 * <p><b>Why this class exists when twelve oracle edit classes already pass.</b> None of them involves
 * a config file holding SQL alongside an unrelated changed file, and the oracle compares fields
 * through a {@code TreeMap} so it normalises order away. The shape had no test, which is exactly how
 * a defect this size lived through feature 157's non-negotiable correctness gate.
 *
 * <p>Every assertion here is on <b>ids and evidence paths</b>, never on counts: a count-based check
 * cannot see dangling-link recovery, which is the half of FR-001 that comes back through a different
 * mechanism (links are never reloaded — they are re-emitted once their targets exist again).
 */
class ConfigSqlTableIncrementalParityTest {

    private static final String PATIENT = "db.table:catalog=@missing;schema=@missing;table=u:PATIENT";

    private static io.effective.retrieval.core.runtime.index.IndexingManifest index(Path root,
            boolean force) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(root, force);
    }

    /**
     * Feature 355 final review, I6. `FullRebuildOracleTest` guards exactly this and says why: a
     * "passing" comparison is meaningless if the second run was secretly a full rebuild. Without it
     * every case in this class goes vacuously green the day the fallback router reclassifies these
     * edit shapes — which is the failure mode, not a hypothetical.
     */
    private static void assertTookIncrementalPath(
            io.effective.retrieval.core.runtime.index.IndexingManifest manifest) {
        assertThat(IncrementalOracleHarness.runType(manifest))
                .as("the re-index must exercise the incremental path, or this class proves nothing")
                .isEqualTo(IncrementalOracleHarness.RunType.INCREMENTAL_REINDEX);
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void project(Path root) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>d</groupId>"
                + "<artifactId>r</artifactId><version>1.0</version></project>\n");
        write(root, "src/main/java/demo/Thing.java",
                "package demo;\npublic class Thing { public String name() { return \"t\"; } }\n");
    }

    private static GraphSnapshot snapshot(Path root) {
        return new GraphSnapshotStore().load(root.resolve(".effective-retrieval/graph-snapshot.json"));
    }

    private static List<String> tableIds(GraphSnapshot snapshot) {
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> "db.table".equals(a.kind()))
                .map(Artifact::id)
                .sorted()
                .toList();
    }

    private static List<String> tableLinkIds(GraphSnapshot snapshot) {
        return java.util.stream.StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(l -> l.targetId().startsWith("db.table:"))
                .map(l -> l.sourceId() + "|" + l.type() + "|" + l.targetId())
                .distinct()
                .sorted()
                .toList();
    }

    private static List<String> evidencePaths(GraphSnapshot snapshot, String artifactId) {
        return snapshot.artifact(artifactId).orElseThrow().evidence().stream()
                .map(e -> e.sourcePath() + ":" + e.lineStart())
                .sorted()
                .toList();
    }

    /**
     * US1. The defect, at the smallest scale that reproduces it: a properties file holding a real
     * SELECT, and an edit to a Java file that has nothing to do with it.
     */
    @Test
    void anUnrelatedJavaEditDoesNotDestroyConfigSqlTables(@TempDir Path root) throws IOException {
        project(root);
        write(root, "src/main/resources/app.properties",
                "ui.update=Update the concept index\nreal.sql=SELECT id FROM patient WHERE x = 1\n");

        index(root, true);
        List<String> fullTables = tableIds(snapshot(root));
        List<String> fullLinks = tableLinkIds(snapshot(root));

        assertThat(fullTables)
                .as("the real SELECT mints patient; the UI string must mint nothing (feature 355 D3)")
                .containsExactly(PATIENT);
        assertThat(fullLinks).hasSize(1);

        Files.writeString(root.resolve("src/main/java/demo/Thing.java"),
                "package demo;\npublic class Thing { public String name() { return \"t2\"; } }\n");
        assertTookIncrementalPath(index(root, false));

        assertThat(tableIds(snapshot(root)))
                .as("every config-SQL db.table survives an unrelated edit")
                .isEqualTo(fullTables);
        assertThat(tableLinkIds(snapshot(root)))
                .as("and so does every link into them — ids WITH BOTH ENDPOINTS, because a count "
                        + "cannot see dangling-link recovery")
                .isEqualTo(fullLinks);
    }

    /**
     * US2 AS1. A table referenced by two files keeps the same provenance whichever file changed —
     * the symptom `347-differential.py` reports as `survivingArtifactsWithMovedEvidence`.
     */
    @Test
    void aTablesEvidenceDoesNotDependOnWhichFileChanged(@TempDir Path root) throws IOException {
        project(root);
        write(root, "src/main/resources/a.properties", "q1=SELECT id FROM patient WHERE a = 1\n");
        write(root, "src/main/resources/b.properties", "q2=SELECT name FROM patient WHERE b = 2\n");

        index(root, true);
        assertThat(evidencePaths(snapshot(root), PATIENT))
                .as("both referencing files contribute evidence, because minting is per file")
                .containsExactly("src/main/resources/a.properties:1", "src/main/resources/b.properties:1");
        Object dupCount = snapshot(root).artifact(PATIENT).orElseThrow()
                .fields().get("duplicateOccurrenceCount");
        assertThat(dupCount)
                .as("FR-005: per-file minting makes the merge observable, and that is a field-level "
                        + "change this feature owns rather than a silent one")
                .isEqualTo(2);

        String fullSourceLocation = snapshot(root).artifact(PATIENT).orElseThrow().sourceLocation();

        Files.writeString(root.resolve("src/main/resources/b.properties"),
                "q2=SELECT name FROM patient WHERE b = 2\nq3=SELECT x FROM patient WHERE c = 3\n");
        assertTookIncrementalPath(index(root, false));

        assertThat(evidencePaths(snapshot(root), PATIENT))
                .as("changing b must not move the table's provenance")
                .containsExactly("src/main/resources/a.properties:1", "src/main/resources/b.properties:1");
        // The `survivingArtifactsWithMovedEvidence` symptom itself: the scalar the differential
        // compares, not just the evidence list. It agrees because `deduplicateArtifactsById` sorts the
        // union by (sourceLocation, id) before its first-wins loop — the single place arrival order is
        // removed — so the survivor is a function of the corpus and not of how the union was
        // assembled. An earlier version of this comment credited pass order instead; that was wrong,
        // and it mattered, because it made a fixed property look like a coincidence.
        assertThat(snapshot(root).artifact(PATIENT).orElseThrow().sourceLocation())
                .isEqualTo(fullSourceLocation);
    }

    /** US2 AS2. The same tree rebuilt twice agrees with itself. */
    @Test
    void twoFullRebuildsOfOneTreeAgree(@TempDir Path a, @TempDir Path b) throws IOException {
        for (Path root : List.of(a, b)) {
            project(root);
            write(root, "src/main/resources/a.properties", "q1=SELECT id FROM patient WHERE a = 1\n");
            write(root, "src/main/resources/b.properties", "q2=SELECT name FROM patient WHERE b = 2\n");
            index(root, true);
        }
        assertThat(tableIds(snapshot(b))).isEqualTo(tableIds(snapshot(a)));
        assertThat(evidencePaths(snapshot(b), PATIENT)).isEqualTo(evidencePaths(snapshot(a), PATIENT));
        assertThat(tableLinkIds(snapshot(b))).isEqualTo(tableLinkIds(snapshot(a)));
    }

    /**
     * D3 at the graph level. A UI string beginning with "Update" is not a database table — and the
     * dangerous case is not the obviously-junk one: `Update concept …` mints no spurious artifact
     * because `concept` may be a REAL table, and instead attaches a UI string's evidence to it.
     */
    @Test
    void aUiStringNeverContributesEvidenceToATable(@TempDir Path root) throws IOException {
        project(root);
        write(root, "src/main/resources/app.properties",
                "ui.a=Update the concept index\nui.b=Update patient records now\n"
                        + "real=SELECT id FROM patient WHERE x = 1\n");
        index(root, true);

        assertThat(tableIds(snapshot(root))).containsExactly(PATIENT);
        assertThat(evidencePaths(snapshot(root), PATIENT))
                .as("`Update patient records now` must not attach itself to the real patient table")
                .containsExactly("src/main/resources/app.properties:3");
    }
}
