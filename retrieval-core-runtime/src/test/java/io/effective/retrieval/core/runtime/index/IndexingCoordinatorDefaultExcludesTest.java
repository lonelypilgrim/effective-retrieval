package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 104 US2: the indexing coordinator applies DEFAULT generated-directory excludes (via the
 * Feature-098 FileSelector) when the profile configures no include/exclude, so generated/local-index
 * output is not indexed; the active defaults are surfaced and an explicit profile overrides them.
 */
class IndexingCoordinatorDefaultExcludesTest {
    @TempDir
    Path projectRoot;

    /** Scenario A + B (SC-003): generated dirs skipped, surfaced via index.generated_dir_skipped. */
    @Test
    void defaultsSkipGeneratedDirsAndSurfaceTheDiagnostic() throws Exception {
        write(projectRoot.resolve("src/main/resources/schema.sql"), "CREATE TABLE foo (id INT);");
        write(projectRoot.resolve(".effective-retrieval/index-manifest.json"), "{}");
        write(projectRoot.resolve("target/generated/Generated.txt"), "generated");
        write(projectRoot.resolve("node_modules/pkg/index.txt"), "vendored");
        write(projectRoot.resolve("api/target/Built.txt"), "built");

        IndexingManifest manifest = coordinator(new FileWalkingPlugin()).index(projectRoot);

        List<String> indexedPaths = artifactPaths(projectRoot);
        assertThat(indexedPaths).containsExactly("src/main/resources/schema.sql");
        assertThat(indexedPaths).noneMatch(path -> path.contains(".effective-retrieval")
                || path.contains("target") || path.contains("node_modules"));

        Diagnostic skipped = manifest.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.GENERATED_DIR_SKIPPED.equals(d.code()))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "expected an index.generated_dir_skipped diagnostic: " + manifest.diagnostics()));
        assertThat(skipped.producer()).isEqualTo("indexing-coordinator");
        assertThat(String.valueOf(skipped.details().get("skippedDirectory"))).contains(".effective-retrieval");
        assertThat(String.valueOf(skipped.details().get("activeDefaultExcludes"))).contains("target/**");
    }

    /** Scenario D (US2.4): no known generated dir present → no diagnostic, normal indexing. */
    @Test
    void cleanProjectEmitsNoGeneratedDirDiagnostic() throws Exception {
        write(projectRoot.resolve("src/main/resources/schema.sql"), "CREATE TABLE foo (id INT);");

        IndexingManifest manifest = coordinator(new FileWalkingPlugin()).index(projectRoot);

        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.GENERATED_DIR_SKIPPED);
        assertThat(artifactPaths(projectRoot)).containsExactly("src/main/resources/schema.sql");
    }

    /** Scenario C (SC-004): an explicit profile DISABLES the defaults and re-includes a target/ path. */
    @Test
    void explicitProfileOverridesDefaultsAndReIncludesGeneratedPath() throws Exception {
        write(projectRoot.resolve("src/main/resources/schema.sql"), "CREATE TABLE foo (id INT);");
        write(projectRoot.resolve("target/generated/Wanted.txt"), "operator wants this");
        // An explicit exclude that does NOT cover target/ disables the broad defaults entirely; selection
        // is now the operator's responsibility, so the target/ file is admitted.
        write(projectRoot.resolve("retrieval-profile.yml"), "exclude:\n  - \".git/**\"\n");

        IndexingManifest manifest = coordinator(new FileWalkingPlugin()).index(projectRoot);

        List<String> indexedPaths = artifactPaths(projectRoot);
        assertThat(indexedPaths).contains("target/generated/Wanted.txt", "src/main/resources/schema.sql");
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.GENERATED_DIR_SKIPPED);
    }

    private List<String> artifactPaths(Path root) {
        List<String> paths = new ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root)).artifacts()
                .forEach(artifact -> paths.add(artifact.sourceLocation()));
        paths.sort(java.util.Comparator.naturalOrder());
        return paths;
    }

    private IndexingCoordinator coordinator(RetrievalPlugin... plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugins));
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    /** Emits one artifact per project file the context selector accepts (relative path = sourceLocation). */
    private static final class FileWalkingPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("file-walk-fixture", "0.1.0", List.of(), List.of(), List.of("doc.file"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of(this::walk);
        }

        private List<Artifact> walk(Path root, ExtractionContext context) {
            List<Artifact> artifacts = new ArrayList<>();
            try (var stream = Files.walk(root)) {
                stream.filter(Files::isRegularFile).forEach(file -> {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    if (relative.equals("retrieval-profile.yml") || !context.accepts(relative)) {
                        return;
                    }
                    Evidence evidence = new Evidence("file-walk-fixture", relative, 1, 1, "file",
                            "file", Confidence.EXACT);
                    artifacts.add(new Artifact("doc.file:" + relative, "doc.file", "root", relative, relative,
                            relative, relative, relative, Map.of(), "file-walk-fixture", "fixture-generation",
                            List.of(evidence)));
                });
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
            return artifacts;
        }
    }
}
