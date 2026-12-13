package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.CompatibilityFingerprint;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (Fix 1, FR-006/SC-003): the CLI {@code index <root> --force} flag is the operator-facing
 * recovery path the INCOMPATIBLE remediation text names. From a detected-INCOMPATIBLE on-disk index, the
 * forced re-index rebuilds from source so a fresh load reports FRESH with a NEW generation id and the
 * current fingerprint — mirroring the service-side {@code RebuildAfterIncompatibilityTest} but driven
 * through the CLI surface. The plain (no {@code --force}) re-index behavior is asserted unchanged.
 */
class CliForcedRecoveryTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void cliIndexWithForceRebuildsIncompatibleIndexToFreshWithNewGeneration() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        stageFreshIndex(root);
        String preGeneration = loadGeneration(root);

        // Tamper the persisted fingerprint so the on-disk index is detected INCOMPATIBLE.
        setFingerprint(root, "1", "10.1", "effective-retrieval/1");
        RetrievalService detector = RetrievalRuntimeFactory
                .withPlugins(List.of(new FixturePlugin())).create(root);
        assertThat(detector.loadStoredIndex(root).freshness()).isEqualTo("INCOMPATIBLE");

        // Recovery via the CLI: `index <root> --force` runs a forced full rebuild (the remediation path).
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        Invocation forced = invoke(facade, "index", root.toString(), "--force", "--format", "plain");

        assertThat(forced.exitCode()).isZero();
        assertThat(forced.stderr()).isEmpty();
        assertThat(forced.stdout()).contains("freshness=FRESH");

        // A fresh load over the rebuilt workspace is FRESH, with the current fingerprint and a NEW generation.
        RetrievalService reloaded = RetrievalRuntimeFactory
                .withPlugins(List.of(new FixturePlugin())).create(root);
        assertThat(reloaded.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
        var manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(manifest.fingerprint()).isEqualTo(CompatibilityFingerprint.current());
        assertThat(manifest.generationId())
                .as("forced rebuild must mint a NEW generation, never serve the pre-rebuild one")
                .isNotEqualTo(preGeneration);
    }

    @Test
    void cliIndexWithoutForceOnAFreshProjectStaysFresh() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        stageFreshIndex(root);

        // The plain (no --force) re-index path is unchanged: a re-index over a compatible FRESH index
        // succeeds and reports FRESH (byte-identical historic behavior; --force is purely additive).
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        Invocation plain = invoke(facade, "index", root.toString(), "--format", "plain");

        assertThat(plain.exitCode()).isZero();
        assertThat(plain.stderr()).isEmpty();
        assertThat(plain.stdout()).contains("freshness=FRESH");
    }

    private void stageFreshIndex(Path root) throws Exception {
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>"
                + "<packaging>jar</packaging></project>");
        write(root.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root).indexProject(root);
    }

    private String loadGeneration(Path root) {
        return new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId();
    }

    private void setFingerprint(Path root, String engine, String lucene, String producer) throws Exception {
        Path file = IndexingCoordinator.manifestPath(root);
        ObjectNode node = (ObjectNode) MAPPER.readTree(file.toFile());
        node.put("engineIndexSchemaVersion", engine);
        node.put("luceneMajorMinor", lucene);
        node.put("producerBuild", producer);
        Files.writeString(file, MAPPER.writeValueAsString(node));
    }

    private Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("forced-recovery-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "forced-recovery-fixture",
                    "fixture-generation", List.of(new Evidence("forced-recovery-fixture",
                    "src/main/java/OrderQuery.java", 1, 1, "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
