package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T014, FR-001/R7): a real index of a tiny fixture stamps the CURRENT fingerprint into the
 * persisted manifest, and the manifest is written LAST (the writer-ordering crash-safety property — the
 * persisted manifest's generation always matches the freshly-committed Lucene generation).
 */
class IndexingCoordinatorStampTest {
    @TempDir
    Path projectRoot;

    @Test
    void persistedManifestCarriesCurrentFingerprint() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot).indexProject(projectRoot);

        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();

        // Feature 272 bumped "1" -> "2"; feature 338 bumped "2" -> "3" (evidencePrecision); feature 343
        // bumped "3" -> "4"; feature 344 bumped "4" -> "5" (spring.http.invokes); feature 351 bumped
        // "5" -> "6" (identifier-aware analysis of the three weighted BM25F fields); feature 367 bumped
        // "6" -> "7" (the spring.http.invokes rendezvous widened its target population); feature 472 bumped
        // "7" -> "8" (the stored-only literalText field); feature 522 bumped "8" -> "9" (feign.http.invokes).
        assertThat(manifest.engineIndexSchemaVersion()).isEqualTo("9");
        assertThat(manifest.luceneMajorMinor()).isEqualTo("10.4");
        assertThat(manifest.producerBuild()).isNotBlank();
        assertThat(manifest.fingerprint()).isEqualTo(CompatibilityFingerprint.current());
    }

    @Test
    void manifestGenerationMatchesFreshlyCommittedLuceneGeneration() throws Exception {
        // Writer-ordering crash-safety: the fingerprinted manifest is written LAST, so its generationId
        // always matches the committed Lucene/snapshot generation (never a current fingerprint over a stale
        // generation). A real index then a manifest read prove the persisted generation is the served one.
        writeProject(projectRoot);
        var status = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot).indexProject(projectRoot);

        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();

        assertThat(manifest.generationId()).isEqualTo(status.artifactGenerationId());
        assertThat(manifest.fingerprint()).isEqualTo(CompatibilityFingerprint.current());
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>"
                + "<packaging>jar</packaging></project>");
        write(root.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("stamp-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "stamp-fixture", "fixture-generation",
                    List.of(new Evidence("stamp-fixture", "src/main/java/OrderQuery.java", 1, 1,
                            "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
