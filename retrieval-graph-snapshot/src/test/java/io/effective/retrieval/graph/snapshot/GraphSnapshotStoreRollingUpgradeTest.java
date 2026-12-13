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
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T028 (SC-003 / FR-005).
 *
 * <p>Rolling-upgrade test: writes a snapshot using the new Feature 054
 * code path, then spawns a subprocess running against
 * {@code pre-054-baseline.jar} (the pinned prior-release binary built at
 * SHA {@code 92e5f33b5e2b9aaedd103376b808fe7ffcb1656f}). Asserts the
 * old binary can load the new file without throwing
 * {@link IllegalArgumentException} from the legacy schema-version check,
 * and that the loaded snapshot has the expected artifact and link counts.
 *
 * <p>This validates that Feature 054 keeps the on-disk schema version at
 * {@code graph-snapshot.v1} per FR-005 (operator rollback safety).
 *
 * <p>The harness Java source lives at
 * {@code src/test/resources/pre054harness/RollingUpgradeHarness.java}.
 * The test compiles it against {@code pre-054-baseline.jar}'s classpath
 * at runtime, then spawns it as a subprocess.
 */
class GraphSnapshotStoreRollingUpgradeTest {

    private static final Path BASELINE_JAR = Path.of("src", "test", "resources", "baselines", "pre-054-baseline.jar")
            .toAbsolutePath().normalize();

    private static final Path HARNESS_SOURCE = Path.of("src", "test", "resources",
            "pre054harness", "RollingUpgradeHarness.java").toAbsolutePath().normalize();

    @TempDir
    Path tempDir;

    @Test
    void preReleaseBinaryLoadsSnapshotWrittenByFeature054() throws Exception {
        // Sanity: required fixtures exist
        assertThat(Files.exists(BASELINE_JAR))
                .as("pre-054-baseline.jar must exist at %s (built by T002)", BASELINE_JAR)
                .isTrue();
        assertThat(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(BASELINE_JAR))))
                .as("the frozen historical compatibility binary must remain byte-identical")
                .isEqualTo("a2e3e2d40091ff034ae2d5b0fbc3c7a3404b202348473e3253f8512d03a530ea");
        assertThat(Files.exists(HARNESS_SOURCE))
                .as("RollingUpgradeHarness.java must exist at %s", HARNESS_SOURCE)
                .isTrue();

        // (1) Write a snapshot via the new Feature 054 code path.
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Artifact c = MigrationFixtures.artifact("java.class:C");
        Link ab = MigrationFixtures.link("java.class:A", "java.class:B", "calls");
        Link bc = MigrationFixtures.link("java.class:B", "java.class:C", "calls");
        GraphSnapshot original = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(a, b, c), List.of(ab, bc));

        Path gzipFile = tempDir.resolve("rolling-upgrade.json");
        new GraphSnapshotStore().save(gzipFile, original);
        // Feature 138: the new save is gzip-framed; the OLD baseline binary reads PLAIN JSON. This test
        // validates the JSON SCHEMA rolling-upgrade (unchanged by 138), so decompress the gzip envelope and
        // feed the plain JSON to the old binary (the envelope is a separate concern; old binaries require a
        // re-index under the pre-public waiver).
        Path snapshotFile = tempDir.resolve("rolling-upgrade-plain.json");
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(Files.newInputStream(gzipFile));
                java.io.OutputStream out = Files.newOutputStream(snapshotFile)) {
            gz.transferTo(out);
        }

        // (2) Compile the harness against the baseline jar's classpath.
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

        // (3) Run the harness as a subprocess with pre-054 jar + compiled
        //     harness on the classpath. The subprocess uses the OLD
        //     GraphSnapshotStore to load the file written by the new code.
        String classpath = classDir + java.io.File.pathSeparator + BASELINE_JAR;
        Process run = new ProcessBuilder(javaPath("java"),
                "-cp", classpath,
                "RollingUpgradeHarness", snapshotFile.toString())
                .redirectErrorStream(true)
                .start();
        String runOutput = readAll(run);
        boolean runFinished = run.waitFor(60, TimeUnit.SECONDS);
        assertThat(runFinished).as("harness must finish within 60s").isTrue();

        // (4) Feature 338 INVERTED this assertion — see the long rationale on the sibling
        // GraphSnapshotStoreRollingUpgrade055Test. In short: 338 adds an eighth component,
        // `precision`, to Evidence, so the snapshot JSON now carries a key the pinned prior-release
        // binary has never seen, and its strict Jackson reader refuses the file. No version of the
        // feature keeps rollback working — omitting the component instead would make precision
        // present via Lucene and absent via a snapshot, i.e. a fact about which path answered rather
        // than about the producer. Sanctioned by the Principle II pre-public rider; inverted rather
        // than deleted so the lost guarantee stays visible in the suite.
        assertThat(runOutput.trim())
                .as("A pre-338 binary must fail CLEANLY on a snapshot carrying `precision`. "
                        + "Subprocess output:\n%s", runOutput)
                .startsWith("FAIL:");
        // This harness prints only the OUTER exception, so unlike the 055 sibling it cannot name the
        // offending field. It therefore pins the weaker property it can actually observe — a clean,
        // reported load failure rather than a crash or a silent partial load. The 055 cell pins the
        // precise cause; stating the division here so nobody later "strengthens" this assertion into
        // one the harness cannot support and then weakens the harness to make it pass.
        assertThat(runOutput)
                .as("the old binary must report a load failure, not crash or half-load")
                .contains("Unable to load graph snapshot");
    }

    private static String javaPath(String tool) {
        String javaHome = System.getProperty("java.home");
        Path bin = Path.of(javaHome, "bin", tool);
        if (Files.exists(bin)) {
            return bin.toString();
        }
        // Fall back to PATH lookup (works on most CI configurations).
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
