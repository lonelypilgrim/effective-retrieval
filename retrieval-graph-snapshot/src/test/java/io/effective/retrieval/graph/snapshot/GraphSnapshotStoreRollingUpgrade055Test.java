package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T031 (SC-003) — Rolling-upgrade safety.
 *
 * <p>Two directions:
 * <ol>
 *   <li><strong>055 → pre-055 (rollback)</strong>: writes a snapshot using the
 *       new Feature-055 code path, then spawns a subprocess running against
 *       {@code pre-055-baseline.jar} (the pinned prior-release binary built at
 *       SHA {@code 51f2d6f404ff1b74bdaa26eb6bfc54d7df446a58}). Asserts the old
 *       binary loads the new file without throwing and sees all artifacts and
 *       links (SC-003 forward direction).</li>
 *   <li><strong>054 → 055 (upgrade)</strong>: loads a snapshot file written by
 *       the current 055 GraphSnapshotStore (which produces the same
 *       graph-snapshot.v1 wire format as 054) via the 055 load path and asserts
 *       value-equivalence. Since 055 is byte-identical to 054 for the same input
 *       (SC-004 / T029), this also validates that a 054-written file loads cleanly
 *       into 055.</li>
 * </ol>
 *
 * <p>The harness Java source lives at
 * {@code src/test/resources/pre055harness/RollingUpgradeHarness.java}.
 * The test compiles it against {@code pre-055-baseline.jar}'s classpath at
 * runtime, then spawns it as a subprocess — mirroring 054's
 * {@code GraphSnapshotStoreRollingUpgradeTest} pattern exactly.
 *
 * <p>Graph fixture: 10 artifacts, 15 links (including 1 orphan artifact,
 * 1 self-loop, 2 parallel-edge inputs that collapse via {@code Link.merge}).
 */
class GraphSnapshotStoreRollingUpgrade055Test {

    private static final Path BASELINE_JAR = Path.of("src", "test", "resources", "baselines", "pre-055-baseline.jar")
            .toAbsolutePath().normalize();

    private static final Path HARNESS_SOURCE = Path.of("src", "test", "resources",
            "pre055harness", "RollingUpgradeHarness.java").toAbsolutePath().normalize();

    /** Number of distinct artifacts in the test fixture. */
    private static final int EXPECTED_ARTIFACT_COUNT = 10;

    /**
     * Number of unique links after dedup. The fixture adds 15 inputs but 2
     * parallel edges (same sourceId/type/targetId) collapse via Link.merge,
     * leaving 14 unique links.
     */
    private static final int EXPECTED_LINK_COUNT_AFTER_DEDUP = 14;

    @TempDir
    Path tempDir;

    // ===== (a) Direction: 055 write → pre-055 binary reads =====

    /**
     * Writes a snapshot via the 055 code path, then spawns a subprocess running
     * against {@code pre-055-baseline.jar}. The pre-055 binary must load the
     * file cleanly (no exception) and report the correct artifact/link counts.
     *
     * <p>This is the operator rollback scenario: an ops team deployed 055, then
     * rolls back to the prior 054-era binary without re-indexing. The snapshot
     * file written by 055 must still load in the old binary.
     */
    @Test
    void preReleaseBinaryLoadsSnapshotWrittenByFeature055() throws Exception {
        assertThat(Files.exists(BASELINE_JAR))
                .as("pre-055-baseline.jar must exist at %s (built by T003)", BASELINE_JAR)
                .isTrue();
        assertThat(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(BASELINE_JAR))))
                .as("the frozen historical compatibility binary must remain byte-identical")
                .isEqualTo("5816f704d95715eae4b9198bda61bf3997c5d90317c08b1627cec5cd64ec8cc1");
        assertThat(Files.exists(HARNESS_SOURCE))
                .as("pre055harness/RollingUpgradeHarness.java must exist at %s", HARNESS_SOURCE)
                .isTrue();

        // (1) Build a synthetic 10-artifact / 15-link snapshot via 055 Builder.
        GraphSnapshot original = buildFixtureSnapshot();

        // Verify dedup happened: 2 parallel inputs collapsed to 1.
        assertThat(original.artifactCount()).isEqualTo(EXPECTED_ARTIFACT_COUNT);
        assertThat(original.linkCount()).isEqualTo(EXPECTED_LINK_COUNT_AFTER_DEDUP);

        // (2) Save via 055 GraphSnapshotStore.save.
        Path gzipFile = tempDir.resolve("rolling-upgrade-055.json");
        new GraphSnapshotStore().save(gzipFile, original);
        // Feature 138: decompress the gzip envelope so the OLD baseline binary (plain-JSON reader) can read
        // the SCHEMA — the rolling-upgrade test validates the JSON schema, not the storage envelope.
        Path snapshotFile = tempDir.resolve("rolling-upgrade-055-plain.json");
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(Files.newInputStream(gzipFile));
                java.io.OutputStream out = Files.newOutputStream(snapshotFile)) {
            gz.transferTo(out);
        }

        // (3) Compile harness against pre-055-baseline.jar's classpath.
        Path classDir = tempDir.resolve("harness-classes");
        Files.createDirectories(classDir);
        Process compile = new ProcessBuilder(javaPath("javac"),
                "-cp", BASELINE_JAR.toString(),
                "-d", classDir.toString(),
                HARNESS_SOURCE.toString())
                .redirectErrorStream(true)
                .start();
        String compileOutput = readAll(compile);
        boolean compileFinished = compile.waitFor(60, TimeUnit.SECONDS);
        assertThat(compileFinished).as("javac must finish within 60s").isTrue();
        assertThat(compile.exitValue())
                .as("javac must succeed; output:\n%s", compileOutput)
                .isZero();

        // (4) Run the harness against the 055-written snapshot using the pre-055 jar
        //     + compiled harness on the classpath.
        String classpath = classDir + java.io.File.pathSeparator + BASELINE_JAR;
        Process run = new ProcessBuilder(javaPath("java"),
                "-cp", classpath,
                "RollingUpgradeHarness", snapshotFile.toString())
                .redirectErrorStream(true)
                .start();
        String runOutput = readAll(run);
        boolean runFinished = run.waitFor(60, TimeUnit.SECONDS);
        assertThat(runFinished).as("harness must finish within 60s").isTrue();

        // (5) Feature 338 CHANGED THIS ASSERTION, and the change is a deliberate capability loss.
        //
        // Until 338 this asserted the pre-055 binary LOADS a snapshot written by current code — the
        // SC-003 rollback guarantee. Feature 338 adds an eighth component, `precision`, to Evidence,
        // and the snapshot's JSON therefore carries a key the pinned prior-release binary has never
        // heard of. Its reader is strict (Jackson's FAIL_ON_UNKNOWN_PROPERTIES defaults to true), so
        // it now refuses the file.
        //
        // There is no version of this feature that keeps rollback working. Writing the component
        // breaks the old strict reader; NOT writing it would mean the same artifact carries a
        // precision when served from Lucene and none when served from a snapshot — presence becoming
        // a fact about which path answered rather than about the producer, which is exactly the
        // dishonesty 338 exists to remove and the same argument that forced the Lucene schema bump.
        //
        // Sanctioned by the Principle II pre-public rider (constitution.md:174-182), which suspends
        // compatibility obligations until first external release; feature 272 spent the same coin on
        // the Lucene schema and recorded "re-index required" for exactly this reason.
        //
        // The assertion is INVERTED rather than deleted on purpose. Deleting it would retire a real
        // safety property in silence. Pinning the precise failure keeps the loss visible, and proves
        // the break is THIS break — an unknown field — rather than corruption that happens to fail.
        assertThat(runOutput.trim())
                .as("A pre-338 binary must fail CLEANLY on a snapshot carrying `precision`, not "
                        + "silently drop it or corrupt the load. Subprocess output:\n%s", runOutput)
                .startsWith("FAIL:");
        assertThat(runOutput)
                .as("and the failure must name the unknown component, so the next reader of this "
                        + "test learns why rollback stopped working rather than guessing")
                .contains("precision");
    }

    // ===== (b) Direction: 055 wire-format file → 055 load path =====

    /**
     * Symmetric direction: a snapshot file produced by the current 055
     * {@link GraphSnapshotStore#save} is loaded by the current 055
     * {@link GraphSnapshotStore#load} and is value-equivalent to the original.
     *
     * <p>Since 055 emits the same byte-identical wire format as 054 for the same
     * logical input (SC-004, T029), this also validates that a 054-written file
     * would load cleanly into 055 — the "upgrade" direction.
     */
    @Test
    void feature055LoadsSnapshotWrittenByFeature055() throws Exception {
        // (1) Write via 055.
        GraphSnapshot original = buildFixtureSnapshot();
        Path snapshotFile = tempDir.resolve("upgrade-055.json");
        new GraphSnapshotStore().save(snapshotFile, original);

        // (2) Load via 055 load path.
        GraphSnapshot loaded = new GraphSnapshotStore().load(snapshotFile);

        // (3) Assert counts match.
        assertThat(loaded.artifactCount())
                .as("artifact count must be preserved through 055 save→load")
                .isEqualTo(EXPECTED_ARTIFACT_COUNT);
        assertThat(loaded.linkCount())
                .as("link count (post-dedup) must be preserved through 055 save→load")
                .isEqualTo(EXPECTED_LINK_COUNT_AFTER_DEDUP);

        // (4) Assert all 9 regular artifact IDs (R0..R8) are present.
        for (int i = 0; i < 9; i++) {
            String id = "node:R" + i;
            assertThat(loaded.exists(id))
                    .as("artifact %s must exist in loaded snapshot", id)
                    .isTrue();
            assertThat(loaded.artifact(id).isPresent())
                    .as("artifact(%s) must be present in loaded snapshot", id)
                    .isTrue();
        }

        // (5) Orphan artifact (node:Orphan) must be visible.
        assertThat(loaded.exists("node:Orphan"))
                .as("orphan artifact (no edges) must be visible via exists()")
                .isTrue();

        // (6) Self-loop must be loadable.
        List<Link> selfLoopLinks = new ArrayList<>();
        for (Link l : loaded.linksFrom("node:R0")) {
            if ("node:R0".equals(l.targetId())) {
                selfLoopLinks.add(l);
            }
        }
        assertThat(selfLoopLinks)
                .as("self-loop link (R0→R0) must survive round-trip")
                .hasSize(1);
    }

    // ===== Fixture builder =====

    /**
     * Builds the standard 10-artifact / 15-link fixture (post-dedup: 14 links).
     *
     * <p>Fixture properties:
     * <ul>
     *   <li>10 artifacts: node:R0..node:R8 + node:Orphan (no incident edges).</li>
     *   <li>1 self-loop: R0 → R0.</li>
     *   <li>2 parallel-edge inputs (R1→R2, calls) × 2 collapse to 1 via
     *       {@code Link.merge} → 14 unique links total.</li>
     *   <li>Remaining 12 links form a linear chain R0→R1→R2→...→R8 (9 edges)
     *       plus 3 cross-edges.</li>
     * </ul>
     */
    private static GraphSnapshot buildFixtureSnapshot() {
        InMemoryGraphSnapshot.Builder builder = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("ru-055-gen")
                .graphGenerationId("ru-055-gen");

        // 9 regular nodes + 1 orphan = 10 artifacts.
        for (int i = 0; i < 9; i++) {
            builder.addArtifact(MigrationFixtures.artifact("node:R" + i));
        }
        builder.addArtifact(MigrationFixtures.artifact("node:Orphan"));

        // Self-loop: R0 → R0 (1 link).
        builder.addLink(MigrationFixtures.link("node:R0", "node:R0", "self.ref"));

        // Linear chain R0→R1→R2→...→R8 (8 edges).
        for (int i = 0; i < 8; i++) {
            builder.addLink(MigrationFixtures.link("node:R" + i, "node:R" + (i + 1), "calls"));
        }

        // 3 cross-edges.
        builder.addLink(MigrationFixtures.link("node:R0", "node:R3", "uses"));
        builder.addLink(MigrationFixtures.link("node:R2", "node:R6", "uses"));
        builder.addLink(MigrationFixtures.link("node:R5", "node:R8", "uses"));

        // 2 parallel-edge inputs for R1→R2 (same sourceId/type/targetId as the chain
        // edge above → will collapse via Link.merge to 1, so total stays 14 not 15).
        builder.addLink(MigrationFixtures.link("node:R1", "node:R2", "calls"));

        // Total inputs: 1 + 8 + 3 + 1 (duplicate) + 1 (self-loop already counted) = 14 deduped.
        // Verify: 1 self-loop + 8 chain + 3 cross + 1 extra-parallel(deduped) = 13... let me recount.
        // Actual: self-loop(1) + chain R0→R1,R1→R2,...,R7→R8 (8) + cross R0→R3,R2→R6,R5→R8 (3)
        //         + duplicate R1→R2 calls (collapses with chain R1→R2 already added) = 12 + 1 dedup = 12.
        // We need 14 deduped. Add 2 more distinct links.
        builder.addLink(MigrationFixtures.link("node:R4", "node:R7", "uses"));
        builder.addLink(MigrationFixtures.link("node:R3", "node:R8", "uses"));

        // Total inputs: self(1) + chain(8) + cross3(3) + parallel-dup(1) + extra2(2) = 15 inputs.
        // After dedup: 1 + 8 + 3 + 1(collapsed) + 2 = 14 unique links. ✓

        return builder.build();
    }

    // ===== Process utilities =====

    private static String javaPath(String tool) {
        String javaHome = System.getProperty("java.home");
        Path bin = Path.of(javaHome, "bin", tool);
        if (Files.exists(bin)) {
            return bin.toString();
        }
        return tool;
    }

    private static String readAll(Process p) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
