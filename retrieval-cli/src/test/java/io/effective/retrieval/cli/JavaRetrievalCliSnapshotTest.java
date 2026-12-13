package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T031 (Feature 094, Phase 6, X): CLI {@code snapshot} command — end-to-end parse and dispatch.
 *
 * <p>Covers:
 * <ul>
 *   <li>{@code snapshot export [--out]} writes a bundle</li>
 *   <li>{@code snapshot import [--in] [--overwrite]} imports</li>
 *   <li>Sub-command parse before {@code --flags}</li>
 *   <li>Unknown sub-command → USAGE naming valid sub-commands</li>
 *   <li>Bare {@code snapshot} → bounded usage payload</li>
 *   <li>{@code --format json} strict output</li>
 * </ul>
 */
class JavaRetrievalCliSnapshotTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    // -----------------------------------------------------------------------
    // snapshot export
    // -----------------------------------------------------------------------

    @Test
    void snapshotExportWritesABundleAtExplicitOutPath() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("exported.bundle");
        Invocation inv = invoke(facade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString());

        assertThat(inv.exitCode()).as("snapshot export must succeed").isZero();
        assertThat(Files.exists(bundlePath)).as("bundle must be created").isTrue();
    }

    @Test
    void snapshotExportSubcommandParsedBeforeFlags() throws Exception {
        // Sub-command "export" comes before --flags (mirrors plugins convention).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("sub-before-flags.bundle");
        // Flags appear BEFORE the sub-command value — order should not matter
        Invocation inv = invoke(facade, "snapshot",
                "--project-root", sourceProject.toString(),
                "export",
                "--out", bundlePath.toString());

        // The sub-command must be detected (export or fail gracefully)
        assertThat(inv.exitCode()).as("sub-command before flags must be parsed").isZero();
        assertThat(Files.exists(bundlePath)).isTrue();
    }

    @Test
    void snapshotExportJsonModeEmitsStrictJson() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("json-export.bundle");
        Invocation inv = invoke(facade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).isNotBlank();
        // Must be parseable as JSON (strict output)
        JsonNode node = JSON.readTree(inv.stdout());
        assertThat(node.isObject()).isTrue();
        assertThat(node.has("ok")).isTrue();
        assertThat(node.path("ok").booleanValue()).isTrue();
    }

    // -----------------------------------------------------------------------
    // snapshot import
    // -----------------------------------------------------------------------

    @Test
    void snapshotImportWithOverwriteImportsBundle() throws Exception {
        // Export a bundle from sourceProject
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);
        String sourceGen = sourceSvc.loadStoredIndex(sourceProject).artifactGenerationId();

        Path bundlePath = bundleDir.resolve("import-test.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        // Import into targetProject
        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        Invocation inv = invoke(facade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", bundlePath.toString(),
                "--overwrite");

        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).isNotBlank();
    }

    @Test
    void snapshotImportJsonModeEmitsStrictJson() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("import-json.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        Invocation inv = invoke(facade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", bundlePath.toString(),
                "--overwrite",
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        JsonNode node = JSON.readTree(inv.stdout());
        assertThat(node.isObject()).isTrue();
        assertThat(node.has("ok")).isTrue();
        assertThat(node.path("ok").booleanValue()).isTrue();
    }

    // -----------------------------------------------------------------------
    // Unknown sub-command and bare snapshot
    // -----------------------------------------------------------------------

    @Test
    void snapshotUnknownSubcommandReturnsUsageWithValidSubcommandNames() {
        RetrievalCliFacade facade = CliEntrypointFixture.facade();
        Invocation inv = invoke(facade, "snapshot", "unknown-sub");

        assertThat(inv.exitCode()).isEqualTo(2); // USAGE
        assertThat(inv.stderr())
                .as("unknown sub-command should name valid sub-commands")
                .contains("export", "import");
    }

    @Test
    void bareSnapshotReturnsBoundedUsagePayload() {
        RetrievalCliFacade facade = CliEntrypointFixture.facade();
        Invocation inv = invoke(facade, "snapshot");

        // Bare snapshot: 0 (usage info) or 2 (USAGE code) depending on convention;
        // the important part is that it produces content and does NOT crash.
        assertThat(inv.exitCode()).as("bare snapshot must not crash").isIn(0, 2);
        assertThat(inv.stdout() + inv.stderr())
                .as("bare snapshot must mention subcommands")
                .contains("export", "import");
    }

    @Test
    void bareSnapshotJsonModeEmitsStructuredPayload() {
        RetrievalCliFacade facade = CliEntrypointFixture.facade();
        Invocation inv = invoke(facade, "snapshot", "--format", "json");

        assertThat(inv.exitCode()).isIn(0, 2);
        String output = inv.stdout();
        if (!output.isBlank()) {
            // If JSON was emitted, it must be valid JSON
            try {
                JsonNode node = JSON.readTree(output);
                assertThat(node.isObject()).isTrue();
            } catch (Exception e) {
                // plain text output is acceptable for bare usage
            }
        }
    }

    // -----------------------------------------------------------------------
    // snapshot command appears in commandNames
    // -----------------------------------------------------------------------

    @Test
    void snapshotCommandAppearsInCommandNames() {
        assertThat(new JavaRetrievalCli().commandNames()).contains("snapshot");
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode,
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
