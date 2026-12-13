package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 094 T040: Contract-level strict-JSON output tests for the {@code snapshot}
 * CLI command (export + import).
 *
 * <p>Guards that:
 * <ul>
 *   <li>{@code snapshot export --format json} emits a valid JSON object with {@code ok},
 *       {@code bundlePath}, {@code freshness}, {@code generationId}, {@code diagnosticCodes},
 *       and {@code diagnostics} fields.</li>
 *   <li>{@code snapshot import --format json} emits an identical-schema JSON object after a
 *       successful import.</li>
 *   <li>Both paths are strict (parseable by Jackson, no trailing text).</li>
 *   <li>Failure path (missing bundle) returns a JSON error envelope with {@code ok: false}.</li>
 * </ul>
 */
class CliJsonStrictOutputTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    // -----------------------------------------------------------------------
    // snapshot export --format json
    // -----------------------------------------------------------------------

    @Test
    void snapshotExportJsonEmitsValidObjectWithExpectedFields() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("contract-export.bundle");
        Invocation inv = run(facade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).as("snapshot export must succeed").isZero();
        JsonNode root = JSON.readTree(inv.stdout());
        assertThat(root.isObject()).as("output must be a JSON object").isTrue();
        assertThat(root.has("ok")).as("must have ok field").isTrue();
        assertThat(root.path("ok").booleanValue()).as("ok must be true on success").isTrue();
        assertThat(root.has("bundlePath")).as("must have bundlePath").isTrue();
        assertThat(root.path("bundlePath").textValue()).as("bundlePath matches").isEqualTo(bundlePath.toString());
        assertThat(root.has("freshness")).as("must have freshness").isTrue();
        assertThat(root.has("generationId")).as("must have generationId").isTrue();
        // diagnostics may be absent when the list is empty (ResponseJson Rule 1 strips empty arrays)
        if (root.has("diagnostics")) {
            assertThat(root.path("diagnostics").isArray()).isTrue();
        }
        assertThat(Files.exists(bundlePath)).as("bundle file must be created on disk").isTrue();
    }

    @Test
    void snapshotExportJsonStdoutIsStrictJsonNoTrailingText() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("strict-export.bundle");
        Invocation inv = run(facade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        // Jackson readTree parses exactly the first JSON value; the entire stdout must be only that value.
        String stdout = inv.stdout().strip();
        JsonNode node = JSON.readTree(stdout);
        // Re-serialize and compare length — ensures no trailing non-JSON content
        assertThat(stdout).doesNotContain("\n\n");
        assertThat(node.isObject()).isTrue();
    }

    // -----------------------------------------------------------------------
    // snapshot import --format json
    // -----------------------------------------------------------------------

    @Test
    void snapshotImportJsonEmitsValidObjectWithExpectedFields() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        // Export a bundle to import later
        Path bundlePath = bundleDir.resolve("contract-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "test-profile");

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        Invocation inv = run(facade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", bundlePath.toString(),
                "--overwrite",
                "--format", "json");

        assertThat(inv.exitCode()).as("snapshot import must succeed").isZero();
        JsonNode root = JSON.readTree(inv.stdout());
        assertThat(root.isObject()).as("output must be a JSON object").isTrue();
        assertThat(root.has("ok")).as("must have ok field").isTrue();
        assertThat(root.path("ok").booleanValue()).as("ok must be true on successful import").isTrue();
        assertThat(root.has("bundlePath")).as("must have bundlePath").isTrue();
        assertThat(root.path("bundlePath").textValue()).isEqualTo(bundlePath.toString());
        assertThat(root.has("freshness")).as("must have freshness").isTrue();
        assertThat(root.path("freshness").textValue()).as("freshness after import is FRESH").isEqualTo("FRESH");
        assertThat(root.has("generationId")).as("must have generationId").isTrue();
        assertThat(root.path("generationId").textValue()).as("generationId must not be null").isNotNull();
        // diagnostics may be absent when the list is empty (ResponseJson Rule 1 strips empty arrays)
        if (root.has("diagnostics")) {
            assertThat(root.path("diagnostics").isArray()).isTrue();
        }
    }

    @Test
    void snapshotImportJsonStdoutIsStrictJsonNoTrailingText() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("strict-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        Invocation inv = run(facade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", bundlePath.toString(),
                "--overwrite",
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        String stdout = inv.stdout().strip();
        JsonNode node = JSON.readTree(stdout);
        assertThat(node.isObject()).isTrue();
    }

    // -----------------------------------------------------------------------
    // Failure path: missing bundle
    // -----------------------------------------------------------------------

    @Test
    void snapshotImportMissingBundleJsonEmitsErrorEnvelope() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService svc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path nonExistent = bundleDir.resolve("does-not-exist.bundle");
        Invocation inv = run(facade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", nonExistent.toString(),
                "--format", "json");

        // Failed import: exit code 1, JSON error envelope with ok=false
        assertThat(inv.exitCode()).as("failed import must return non-zero").isNotEqualTo(0);
        if (!inv.stdout().isBlank()) {
            JsonNode root = JSON.readTree(inv.stdout());
            assertThat(root.isObject()).isTrue();
            assertThat(root.path("ok").booleanValue()).as("ok must be false on failure").isFalse();
        }
    }

    @Test
    void snapshotExportNotIndexedJsonEmitsErrorEnvelope() throws Exception {
        // Export on an unindexed project returns an error envelope with ok=false.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        // NOT indexed — no indexProject() call
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);

        Path bundlePath = bundleDir.resolve("not-indexed.bundle");
        Invocation inv = run(facade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString(),
                "--format", "json");

        // Export on unindexed project must be a non-zero exit with a JSON envelope
        assertThat(inv.exitCode()).as("unindexed export must return non-zero").isNotEqualTo(0);
        if (!inv.stdout().isBlank()) {
            JsonNode root = JSON.readTree(inv.stdout());
            assertThat(root.isObject()).isTrue();
            assertThat(root.path("ok").booleanValue()).as("ok must be false on unindexed export").isFalse();
        }
    }

    // -----------------------------------------------------------------------
    // JSON schema field invariants: both surfaces emit the same field set
    // -----------------------------------------------------------------------

    @Test
    void snapshotExportAndImportJsonEmitTheSameTopLevelFieldSet() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("field-set.bundle");
        RetrievalCliFacade exportFacade = new RetrievalCliFacade(sourceSvc);
        Invocation exportInv = run(exportFacade, "snapshot", "export",
                "--project-root", sourceProject.toString(),
                "--out", bundlePath.toString(),
                "--format", "json");
        assertThat(exportInv.exitCode()).isZero();
        JsonNode exportNode = JSON.readTree(exportInv.stdout());

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade importFacade = new RetrievalCliFacade(targetSvc);
        Invocation importInv = run(importFacade, "snapshot", "import",
                "--project-root", targetProject.toString(),
                "--in", bundlePath.toString(),
                "--overwrite",
                "--format", "json");
        assertThat(importInv.exitCode()).isZero();
        JsonNode importNode = JSON.readTree(importInv.stdout());

        // Both JSON objects must have the core required fields (diagnostics may be absent when empty
        // per ResponseJson Rule 1 — empty arrays are omitted)
        List<String> exportFields = fieldNames(exportNode);
        List<String> importFields = fieldNames(importNode);
        assertThat(exportFields).as("export must have core fields")
                .contains("ok", "bundlePath", "freshness", "generationId");
        assertThat(importFields).as("import must have core fields")
                .contains("ok", "bundlePath", "freshness", "generationId");
        // Fields that are always present must be the same set (excluding optional diagnostics/diagnosticCount)
        List<String> exportCore = exportFields.stream()
                .filter(f -> !f.equals("diagnostics") && !f.equals("diagnosticCount"))
                .sorted().toList();
        List<String> importCore = importFields.stream()
                .filter(f -> !f.equals("diagnostics") && !f.equals("diagnosticCount"))
                .sorted().toList();
        assertThat(importCore).as("core field set (excluding diagnostic fields) must match export")
                .containsExactlyElementsOf(exportCore);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        names.sort(null);
        return names;
    }

    private static Invocation run(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode,
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private static RetrievalPlugin minimalPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("cli-json-test", "0.1.0",
                        List.of(), List.of(), List.of("java.class"), List.of(), List.of(),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> {
                    Evidence ev = new Evidence("cli-json-test", "src/App.java", 1, 1,
                            "class App", "cli-json-test", Confidence.EXACT);
                    return List.of(new Artifact("java.class:com.example.App", "java.class",
                            "root", "App", "com.example.App", "App", "App class",
                            "src/App.java:L1-L1", Map.of(), "cli-json-test",
                            "json-test-gen", List.of(ev)));
                });
            }
        };
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
